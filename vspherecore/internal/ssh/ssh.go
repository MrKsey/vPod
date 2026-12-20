// Package ssh implements the read-only SSH channel to ESXi: host key TOFU
// pinning, whitelisted esxcli/vim-cmd commands, log tailing and status.
// A free-form command line is never accepted.
package ssh

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"net"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	xssh "golang.org/x/crypto/ssh"

	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/vim25/mo"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/logbuf"
	"app.vpod.core/internal/session"
	"app.vpod.core/internal/transport"
)

// HostKeyMismatchError is returned when the SSH host key differs from the
// pinned fingerprint.
type HostKeyMismatchError struct {
	Want string
	Got  string
}

func (e *HostKeyMismatchError) Error() string {
	return fmt.Sprintf("SSH host key mismatch: expected %s, got %s", transport.FormatColon(e.Want), transport.FormatColon(e.Got))
}

// ErrorCode implements the codedError contract.
func (e *HostKeyMismatchError) ErrorCode() errs.Code { return errs.CodeSSHHostKeyMismatch }

// ErrorHint implements the codedError contract.
func (e *HostKeyMismatchError) ErrorHint() string {
	return "SSH host key changed; verify the fingerprint manually and reconnect"
}

// Retryable implements the codedError contract.
func (e *HostKeyMismatchError) Retryable() bool { return false }

// ErrorDetails implements the codedError contract.
func (e *HostKeyMismatchError) ErrorDetails() map[string]any {
	return map[string]any{"expected": transport.FormatColon(e.Want), "got": transport.FormatColon(e.Got)}
}

// ExecResult is the data of ssh.exec.
type ExecResult struct {
	Stdout     string `json:"stdout"`
	Stderr     string `json:"stderr"`
	ExitCode   int    `json:"exitCode"`
	DurationMs int64  `json:"durationMs"`
	Mutating   bool   `json:"mutating"`
}

// LogsResult is the data of ssh.logs.
type LogsResult struct {
	Lines []string `json:"lines"`
}

// StatusResult is the data of ssh.status.
type StatusResult struct {
	Enabled         bool    `json:"enabled"`
	Reachable       bool    `json:"reachable"`
	HostKeySha256   *string `json:"hostKeySha256"`
	ShellTimeoutSec *int64  `json:"shellTimeoutSec"`
}

// LicenseFeature is one feature entry from the license properties
// ("feature = key (\"label\")").
type LicenseFeature struct {
	Key   string
	Label string
}

// LicenseInfo is the parsed output of "vim-cmd vimsvc/license --show".
type LicenseInfo struct {
	VmodlKey       string
	Name           string
	Total          string
	Used           string
	Unit           string
	IsFree         bool
	Known          bool
	ProductName    string
	ProductVersion string
	CountDisabled  string
	FileVersion    string
	Features       []LicenseFeature
}

// Algorithm lists: modern algorithms first, legacy ones appended for old ESXi.
var (
	hostKeyAlgorithms = []string{
		"ssh-ed25519",
		"ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521",
		"rsa-sha2-512", "rsa-sha2-256", "ssh-rsa", "ssh-dss",
	}
	keyExchanges = []string{
		"curve25519-sha256", "curve25519-sha256@libssh.org",
		"ecdh-sha2-nistp256", "ecdh-sha2-nistp384", "ecdh-sha2-nistp521",
		"diffie-hellman-group14-sha256", "diffie-hellman-group16-sha512",
		"diffie-hellman-group14-sha1", "diffie-hellman-group1-sha1",
	}
	ciphers = []string{
		"aes128-gcm@openssh.com", "aes256-gcm@openssh.com", "chacha20-poly1305@openssh.com",
		"aes128-ctr", "aes192-ctr", "aes256-ctr",
		"aes128-cbc", "aes256-cbc", "3des-cbc",
	}
	macs = []string{
		"hmac-sha2-256-etm@openssh.com", "hmac-sha2-512-etm@openssh.com",
		"hmac-sha2-256", "hmac-sha2-512", "hmac-sha1", "hmac-sha1-96",
	}
)

var legacyAlgorithms = map[string]bool{
	"ssh-rsa": true, "ssh-dss": true,
	"diffie-hellman-group14-sha1": true, "diffie-hellman-group1-sha1": true,
	"aes128-cbc": true, "aes256-cbc": true, "3des-cbc": true,
	"hmac-sha1": true, "hmac-sha1-96": true,
}

// commandSpec describes one whitelisted command.
type commandSpec struct {
	mask     bool
	mutating bool
	long     bool
	// secret — значение, которое нельзя возвращать в выводе (например, пароль).
	secret string
}

// serviceIDs — whitelist идентификаторов служб ESXi.
var serviceIDs = map[string]bool{
	"TSM-SSH": true,
	"TSM":     true,
	"ntpd":    true,
	"snmpd":   true,
	"hostd":   true,
	"vpxa":    true,
	"DCUI":    true,
}

var (
	sshIDRe           = regexp.MustCompile(`^[A-Za-z0-9._-]{1,64}$`)
	sshAccountRe      = regexp.MustCompile(`^[A-Za-z0-9._-]{1,32}$`)
	sshReasonRe       = regexp.MustCompile(`^[A-Za-z0-9 ._-]{1,80}$`)
	sshPasswordRe     = regexp.MustCompile(`^[A-Za-z0-9._@!#%+=~^,-]{1,64}$`)
	sshDescRe         = regexp.MustCompile(`^[A-Za-z0-9 ._-]{0,80}$`)
	sshHostRe         = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?$`)
	sshDomainRe       = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9.-]{0,253}[A-Za-z0-9])?$`)
	sshAdvancedPathRe = regexp.MustCompile(`^/[A-Za-z0-9_./-]{1,128}$`)
)

func stringParam(params map[string]any, key string) (string, bool, error) {
	raw, ok := params[key]
	if !ok || raw == nil {
		return "", false, nil
	}
	s, ok := raw.(string)
	if !ok {
		return "", false, errs.New(errs.CodeInternal, "parameter "+key+" must be a string", "pass a string value", false, nil)
	}
	return s, true, nil
}

func boolParam(params map[string]any, key string) (bool, bool, error) {
	raw, ok := params[key]
	if !ok || raw == nil {
		return false, false, nil
	}
	switch v := raw.(type) {
	case bool:
		return v, true, nil
	case string:
		b, err := strconv.ParseBool(strings.TrimSpace(strings.ToLower(v)))
		if err != nil {
			return false, false, errs.New(errs.CodeInternal, "parameter "+key+" must be a boolean", "pass true or false", false, nil)
		}
		return b, true, nil
	case float64:
		if v == 0 {
			return false, true, nil
		}
		if v == 1 {
			return true, true, nil
		}
	case int:
		if v == 0 {
			return false, true, nil
		}
		if v == 1 {
			return true, true, nil
		}
	}
	return false, false, errs.New(errs.CodeInternal, "parameter "+key+" must be a boolean", "pass true or false", false, nil)
}

func intParam(params map[string]any, key string) (int64, bool, error) {
	raw, ok := params[key]
	if !ok || raw == nil {
		return 0, false, nil
	}
	switch v := raw.(type) {
	case float64:
		if v != float64(int64(v)) {
			return 0, false, errs.New(errs.CodeInternal, "parameter "+key+" must be an integer", "pass an integer value", false, nil)
		}
		return int64(v), true, nil
	case int:
		return int64(v), true, nil
	case int64:
		return v, true, nil
	case string:
		n, err := strconv.ParseInt(strings.TrimSpace(v), 10, 64)
		if err != nil {
			return 0, false, errs.New(errs.CodeInternal, "parameter "+key+" must be an integer", "pass an integer value", false, nil)
		}
		return n, true, nil
	}
	return 0, false, errs.New(errs.CodeInternal, "parameter "+key+" must be an integer", "pass an integer value", false, nil)
}

func boolText(b bool) string {
	if b {
		return "true"
	}
	return "false"
}

// logFiles is the whitelist of files readable through ssh.logs.
var logFiles = map[string]bool{
	"vmkernel.log":   true,
	"hostd.log":      true,
	"vobd.log":       true,
	"vmkwarning.log": true,
	"vmksummary.log": true,
	"syslog.log":     true,
	"auth.log":       true,
	"shell.log":      true,
	"vpxa.log":       true,
	"fdm.log":        true,
	"esxupdate.log":  true,
}

// advancedPaths is the whitelist of esxcli advanced settings.
var advancedPaths = map[string]bool{
	"/UserVars/ESXiShellInteractiveTimeOut": true,
	"/UserVars/ESXiShellTimeOut":            true,
}

// formatParam validates the optional "format" parameter of esxcli commands.
func formatParam(params map[string]any) (string, error) {
	raw, ok := params["format"]
	if !ok || raw == nil {
		return "", nil
	}
	f := strings.ToLower(strings.TrimSpace(fmt.Sprint(raw)))
	switch f {
	case "", "keyvalue", "xml", "csv":
		return f, nil
	case "json":
		return "", errs.New(errs.CodeInternal, "json format is not supported by ESXi 6.7", "allowed: keyvalue, xml, csv", false, nil)
	}
	return "", errs.New(errs.CodeInternal, "invalid output format: "+f, "allowed: keyvalue, xml, csv", false, nil)
}

func esxcliCmd(format, rest string) string {
	if format == "" {
		return "esxcli " + rest
	}
	return "esxcli --formatter=" + format + " " + rest
}

// BuildCommand turns a whitelisted command name and typed params into a
// command line. It never accepts a free-form command string.
func BuildCommand(name string, params map[string]any) (string, commandSpec, error) {
	if params == nil {
		params = map[string]any{}
	}
	switch name {
	case "esxcli.help":
		return "esxcli --help", commandSpec{}, nil
	case "esxcli.system.help":
		return "esxcli system --help", commandSpec{}, nil
	case "system.version.get":
		f, err := formatParam(params)
		if err != nil {
			return "", commandSpec{}, err
		}
		return esxcliCmd(f, "system version get"), commandSpec{}, nil
	case "system.maintenanceMode.get":
		return "esxcli system maintenanceMode get", commandSpec{}, nil
	case "system.account.list":
		return "esxcli system account list", commandSpec{}, nil
	case "system.service.list":
		return "esxcli system service list", commandSpec{}, nil
	case "system.settings.advanced.get":
		path, ok := params["path"]
		if !ok || path == nil {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "path is empty", "allowed: /UserVars/ESXiShellInteractiveTimeOut, /UserVars/ESXiShellTimeOut", false, nil)
		}
		p := strings.TrimSpace(fmt.Sprint(path))
		if !advancedPaths[p] {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "path is not in the whitelist", "allowed: /UserVars/ESXiShellInteractiveTimeOut, /UserVars/ESXiShellTimeOut", false, nil)
		}
		return "esxcli system settings advanced list -o " + p, commandSpec{}, nil
	case "network.nic.list":
		f, err := formatParam(params)
		if err != nil {
			return "", commandSpec{}, err
		}
		return esxcliCmd(f, "network nic list"), commandSpec{}, nil
	case "network.firewall.ruleset.list":
		return "esxcli network firewall ruleset list", commandSpec{}, nil
	case "hardware.ipmi.sdr.list":
		return "esxcli hardware ipmi sdr list", commandSpec{}, nil
	case "license.show":
		return "vim-cmd vimsvc/license --show", commandSpec{mask: true}, nil
	case "system.service.set":
		id, ok, err := stringParam(params, "id")
		if err != nil {
			return "", commandSpec{}, err
		}
		id = strings.TrimSpace(id)
		if !ok || !serviceIDs[id] {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "service id is not allowed: "+id, "allowed: TSM-SSH, TSM, ntpd, snmpd, hostd, vpxa, DCUI", false, nil)
		}
		enabled, eok, err := boolParam(params, "enabled")
		if err != nil {
			return "", commandSpec{}, err
		}
		if !eok {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "enabled is required", "pass true or false", false, nil)
		}
		return "esxcli system service set --id=" + id + " --enabled=" + boolText(enabled), commandSpec{mutating: true}, nil
	case "system.shutdown.reboot", "system.shutdown.poweroff":
		delay, dok, err := intParam(params, "delay")
		if err != nil {
			return "", commandSpec{}, err
		}
		if !dok || delay < 5 || delay > 600 {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "delay is out of range", "allowed: 5..600 seconds", false, nil)
		}
		reason, rok, err := stringParam(params, "reason")
		if err != nil {
			return "", commandSpec{}, err
		}
		reason = strings.TrimSpace(reason)
		if !rok || !sshReasonRe.MatchString(reason) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid shutdown reason", "use 1..80 characters: letters, digits, space, '.', '_', '-'", false, nil)
		}
		action := "reboot"
		if name == "system.shutdown.poweroff" {
			action = "poweroff"
		}
		return "esxcli system shutdown " + action + " -d " + strconv.FormatInt(delay, 10) + ` -r "` + reason + `"`, commandSpec{mutating: true}, nil
	case "system.maintenance.enter":
		return "vim-cmd hostsvc/maintenance_mode_enter", commandSpec{mutating: true}, nil
	case "system.maintenance.exit":
		return "vim-cmd hostsvc/maintenance_mode_exit", commandSpec{mutating: true}, nil
	case "network.firewall.ruleset.set":
		id, ok, err := stringParam(params, "id")
		if err != nil {
			return "", commandSpec{}, err
		}
		id = strings.TrimSpace(id)
		if !ok || !sshIDRe.MatchString(id) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid firewall ruleset id", "allowed characters: letters, digits, '.', '_', '-' (1..64)", false, nil)
		}
		allowed, aok, err := boolParam(params, "allowed")
		if err != nil {
			return "", commandSpec{}, err
		}
		if !aok {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "allowed is required", "pass true or false", false, nil)
		}
		return "esxcli network firewall ruleset set --ruleset-id=" + id + " --allowed=" + boolText(allowed), commandSpec{mutating: true}, nil
	case "network.vswitch.add":
		name, ok, err := stringParam(params, "name")
		if err != nil {
			return "", commandSpec{}, err
		}
		name = strings.TrimSpace(name)
		if !ok || !sshIDRe.MatchString(name) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid vSwitch name", "allowed characters: letters, digits, '.', '_', '-' (1..64)", false, nil)
		}
		cmd := "esxcli network vswitch standard add --vswitch-name=" + name
		mtu, mok, err := intParam(params, "mtu")
		if err != nil {
			return "", commandSpec{}, err
		}
		if mok {
			if mtu < 1500 || mtu > 9000 {
				return "", commandSpec{}, errs.New(errs.CodeInternal, "mtu is out of range", "allowed: 1500..9000", false, nil)
			}
			cmd += " --mtu=" + strconv.FormatInt(mtu, 10)
		}
		return cmd, commandSpec{mutating: true}, nil
	case "network.portgroup.add":
		name, ok, err := stringParam(params, "name")
		if err != nil {
			return "", commandSpec{}, err
		}
		name = strings.TrimSpace(name)
		if !ok || !sshIDRe.MatchString(name) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid portgroup name", "allowed characters: letters, digits, '.', '_', '-' (1..64)", false, nil)
		}
		vswitch, vok, err := stringParam(params, "vswitch")
		if err != nil {
			return "", commandSpec{}, err
		}
		vswitch = strings.TrimSpace(vswitch)
		if !vok || !sshIDRe.MatchString(vswitch) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid vSwitch name", "allowed characters: letters, digits, '.', '_', '-' (1..64)", false, nil)
		}
		cmd := "esxcli network vswitch standard portgroup add --portgroup-name=" + name + " --vswitch-name=" + vswitch
		vlan, vlok, err := intParam(params, "vlan")
		if err != nil {
			return "", commandSpec{}, err
		}
		if vlok {
			if vlan < 0 || vlan > 4094 {
				return "", commandSpec{}, errs.New(errs.CodeInternal, "vlan is out of range", "allowed: 0..4094", false, nil)
			}
			cmd += " --vlan-id=" + strconv.FormatInt(vlan, 10)
		}
		return cmd, commandSpec{mutating: true}, nil
	case "network.ip.dns.add", "network.ip.dns.remove":
		server, ok, err := stringParam(params, "server")
		if err != nil {
			return "", commandSpec{}, err
		}
		server = strings.TrimSpace(server)
		if !ok || net.ParseIP(server) == nil {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid DNS server address", "provide an IPv4 or IPv6 address", false, nil)
		}
		action := "add"
		if name == "network.ip.dns.remove" {
			action = "remove"
		}
		return "esxcli network ip dns server " + action + " --server=" + server, commandSpec{mutating: true}, nil
	case "system.hostname.set":
		host, ok, err := stringParam(params, "host")
		if err != nil {
			return "", commandSpec{}, err
		}
		host = strings.TrimSpace(host)
		if !ok || !sshHostRe.MatchString(host) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid host name", "use 1..63 letters, digits and hyphens; no dots", false, nil)
		}
		domain, dok, err := stringParam(params, "domain")
		if err != nil {
			return "", commandSpec{}, err
		}
		domain = strings.TrimSpace(domain)
		if !dok || !sshDomainRe.MatchString(domain) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid domain name", "use a DNS domain name like example.com", false, nil)
		}
		return "esxcli system hostname set --host=" + host + " --domain=" + domain, commandSpec{mutating: true}, nil
	case "system.ntp.set":
		enabled, ok, err := boolParam(params, "enabled")
		if err != nil {
			return "", commandSpec{}, err
		}
		if !ok {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "enabled is required", "pass true or false", false, nil)
		}
		return "esxcli system ntp set --enabled=" + boolText(enabled), commandSpec{mutating: true}, nil
	case "system.ntp.server.add":
		server, ok, err := stringParam(params, "server")
		if err != nil {
			return "", commandSpec{}, err
		}
		server = strings.TrimSpace(server)
		if !ok || (net.ParseIP(server) == nil && !sshDomainRe.MatchString(server)) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid NTP server", "provide an IP address or hostname", false, nil)
		}
		return "esxcli system ntp server add --server=" + server, commandSpec{mutating: true}, nil
	case "system.account.add":
		id, ok, err := stringParam(params, "id")
		if err != nil {
			return "", commandSpec{}, err
		}
		id = strings.TrimSpace(id)
		if !ok || !sshAccountRe.MatchString(id) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid account id", "allowed characters: letters, digits, '.', '_', '-' (1..32)", false, nil)
		}
		password, pok, err := stringParam(params, "password")
		if err != nil {
			return "", commandSpec{}, err
		}
		if !pok || password == "" {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "password is empty", "provide a non-empty password", false, nil)
		}
		if !sshPasswordRe.MatchString(password) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid password", "use 1..64 characters: letters, digits, '.', '_', '@', '!', '#', '%', '+', '=', '~', '^', ',', '-'", false, nil)
		}
		desc, _, err := stringParam(params, "description")
		if err != nil {
			return "", commandSpec{}, err
		}
		desc = strings.TrimSpace(desc)
		if !sshDescRe.MatchString(desc) {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid description", "use at most 80 characters: letters, digits, space, '.', '_', '-'", false, nil)
		}
		cmd := "esxcli system account add -i " + id + " -p " + password + ` -c "` + desc + `" -d "` + desc + `"`
		return cmd, commandSpec{mutating: true, secret: password}, nil
	case "system.settings.advanced.set":
		path, ok, err := stringParam(params, "path")
		if err != nil {
			return "", commandSpec{}, err
		}
		path = strings.TrimSpace(path)
		if !ok || !sshAdvancedPathRe.MatchString(path) || strings.Contains(path, "..") {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "invalid advanced setting path", "use a path like /UserVars/ESXiShellTimeOut (1..128 chars)", false, nil)
		}
		value, vok, err := intParam(params, "value")
		if err != nil {
			return "", commandSpec{}, err
		}
		if !vok {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "value is required", "pass an integer value", false, nil)
		}
		return "esxcli system settings advanced set -o " + path + " -i " + strconv.FormatInt(value, 10), commandSpec{mutating: true}, nil
	case "storage.core.adapter.rescan":
		return "esxcli storage core adapter rescan --all", commandSpec{mutating: true}, nil
	case "system.snmp.set":
		enabled, ok, err := boolParam(params, "enabled")
		if err != nil {
			return "", commandSpec{}, err
		}
		if !ok {
			return "", commandSpec{}, errs.New(errs.CodeInternal, "enabled is required", "pass true or false", false, nil)
		}
		return "esxcli system snmp set --enable=" + boolText(enabled), commandSpec{mutating: true}, nil
	case "system.support.bundle":
		return "vm-support", commandSpec{mutating: true, long: true}, nil
	}
	return "", commandSpec{}, errs.New(errs.CodeInternal, "command is not in the whitelist: "+name, "use one of the allowed ssh.exec commands", false, nil)
}

var (
	licenseKeyRe = regexp.MustCompile(`[A-Z0-9]{5}(?:-[A-Z0-9]{5}){4,}`)
	longHexRe    = regexp.MustCompile(`[A-Fa-f0-9]{16,}`)
)

// MaskLicenseText hides license keys and long hex sequences.
func MaskLicenseText(s string) string {
	s = licenseKeyRe.ReplaceAllString(s, "****-****-****-****-****")
	s = longHexRe.ReplaceAllString(s, "****")
	return s
}

func truncate(s string, max int) (string, bool) {
	if len(s) <= max {
		return s, false
	}
	return s[:max] + "\n...[truncated]", true
}

func tcpReachable(ctx context.Context, host string, port string, timeout time.Duration) bool {
	d := net.Dialer{Timeout: timeout}
	c, err := d.DialContext(ctx, "tcp", net.JoinHostPort(host, port))
	if err != nil {
		return false
	}
	_ = c.Close()
	return true
}

func serviceEnabled(ctx context.Context, s *session.Session, key string) (bool, error) {
	ref, err := s.HostRefOrErr()
	if err != nil {
		return false, err
	}
	var hs mo.HostSystem
	if err := s.PC.RetrieveOne(ctx, ref, []string{"configManager.serviceSystem"}, &hs); err != nil {
		return false, errs.FromError(err)
	}
	if hs.ConfigManager.ServiceSystem == nil || hs.ConfigManager.ServiceSystem.Value == "" {
		return false, errs.New(errs.CodePropertyNotFound, "configManager.serviceSystem is missing", "the host did not report HostServiceSystem", false, nil)
	}
	ss := object.NewHostServiceSystem(s.Vim, *hs.ConfigManager.ServiceSystem)
	services, err := ss.Service(ctx)
	if err != nil {
		return false, errs.FromError(err)
	}
	for _, svc := range services {
		if svc.Key == key {
			return svc.Running, nil
		}
	}
	return false, nil
}

// QuickStatus checks whether TSM-SSH is running and TCP port 22 is reachable
// without performing an SSH handshake.
func QuickStatus(ctx context.Context, s *session.Session) (enabled, reachable bool, warnings []string) {
	warnings = []string{}
	en, err := serviceEnabled(ctx, s, "TSM-SSH")
	if err != nil {
		warnings = append(warnings, "could not determine TSM-SSH state: "+shortErr(err))
	}
	reachable = tcpReachable(ctx, s.BaseURL.Hostname(), "22", 2*time.Second)
	return en, reachable, warnings
}

// dial opens an SSH connection with host key pinning and context cancelation.
func dial(ctx context.Context, s *session.Session, timeout time.Duration) (*xssh.Client, error) {
	host := s.BaseURL.Hostname()
	addr := net.JoinHostPort(host, "22")
	user := s.User
	pass := s.Password()
	if pass == "" {
		return nil, errs.New(errs.CodeSSHAuthFailed, "no password for SSH authentication", "run session.connect", false, nil)
	}
	expected := s.SSHPin()
	var (
		gotKey     string
		hostKeyErr error
	)
	cfg := &xssh.ClientConfig{
		User: user,
		Auth: []xssh.AuthMethod{
			xssh.Password(pass),
			xssh.KeyboardInteractive(func(name, instruction string, questions []string, echos []bool) ([]string, error) {
				answers := make([]string, len(questions))
				for i := range questions {
					answers[i] = pass
				}
				return answers, nil
			}),
		},
		HostKeyCallback: func(hostname string, remote net.Addr, key xssh.PublicKey) error {
			got := transport.Sha256Hex(key.Marshal())
			gotKey = got
			if expected != "" && got != expected {
				hostKeyErr = &HostKeyMismatchError{Want: expected, Got: got}
				return hostKeyErr
			}
			return nil
		},
		Config: xssh.Config{
			KeyExchanges: keyExchanges,
			Ciphers:      ciphers,
			MACs:         macs,
		},
		HostKeyAlgorithms: hostKeyAlgorithms,
		Timeout:           timeout,
	}
	d := net.Dialer{Timeout: timeout}
	conn, err := d.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, dialError(err)
	}
	if deadline, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(deadline)
	}
	c, chans, reqs, err := xssh.NewClientConn(conn, addr, cfg)
	if err != nil {
		_ = conn.Close()
		if hostKeyErr != nil {
			return nil, hostKeyErr
		}
		return nil, handshakeError(err)
	}
	if expected == "" && gotKey != "" {
		s.SetSSHPin(gotKey)
		logbuf.Default().Info("ssh: TOFU host key pin stored host=%s sha256=%s", s.HostID, transport.FormatColon(gotKey))
	}
	// Отмена контекста должна прерывать выполняемую команду.
	done := make(chan struct{})
	go func() {
		select {
		case <-ctx.Done():
			_ = conn.Close()
		case <-done:
		}
	}()
	client := xssh.NewClient(c, chans, reqs)
	go func() {
		// Закрываем канал done при закрытии клиента, чтобы не текла горутина.
		_ = client.Wait()
		close(done)
	}()
	return client, nil
}

func dialError(err error) error {
	if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
		return errs.FromError(err)
	}
	mapped := errs.FromError(err)
	low := strings.ToLower(err.Error())
	switch {
	case mapped.Code == errs.CodeCancelled, mapped.Code == errs.CodeTimeout:
		// Таймаут установления TCP-соединения к порту 22 трактуем как недоступность SSH.
		if mapped.Code == errs.CodeTimeout && (strings.Contains(low, "i/o timeout") || strings.Contains(low, "connectex")) {
			return errs.New(errs.CodeSSHDisabled, "port 22 is unreachable: "+errs.SanitizeText(err.Error()), "enable the TSM-SSH service on the host and check ESXi firewall rules", false, map[string]any{"reason": "dial timeout"})
		}
		return mapped
	case strings.Contains(low, "connection refused") || strings.Contains(low, "no route to host") || strings.Contains(low, "network is unreachable"):
		return errs.New(errs.CodeSSHDisabled, "SSH port 22 is unreachable: "+errs.SanitizeText(err.Error()), "enable the TSM-SSH service on the host (Host Client → Manage → Services → TSM-SSH → Start)", false, map[string]any{"reason": "connection refused"})
	}
	return mapped
}

func handshakeError(err error) error {
	low := strings.ToLower(err.Error())
	if strings.Contains(low, "unable to authenticate") {
		return errs.New(errs.CodeSSHAuthFailed, "SSH authentication rejected", "check that the ESXi user name and password work for SSH", false, nil)
	}
	if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
		return errs.FromError(err)
	}
	if ne, ok := err.(net.Error); ok && ne.Timeout() {
		return errs.New(errs.CodeTimeout, "SSH handshake timed out", "the host did not respond in time", true, nil)
	}
	return errs.New(errs.CodeInternal, "SSH handshake: "+errs.SanitizeText(err.Error()), "check the ESXi SSH server version and algorithms", false, nil)
}

// RunWhitelist executes a whitelisted command over a fresh SSH connection.
func RunWhitelist(ctx context.Context, s *session.Session, command string, params map[string]any) (*ExecResult, []string, error) {
	cmd, spec, err := BuildCommand(command, params)
	if err != nil {
		return nil, nil, err
	}
	if spec.long {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, 600*time.Second)
		defer cancel()
	}
	client, err := dial(ctx, s, 15*time.Second)
	if err != nil {
		return nil, nil, err
	}
	defer client.Close()
	res, err := runOnClient(ctx, client, command, cmd, spec)
	if err != nil {
		return res, nil, err
	}
	return res, nil, nil
}

// runOnClient executes one whitelisted command over an existing SSH client.
// It is used both by RunWhitelist and by Status to avoid opening a second SSH
// connection (and thus a second login on the host) for one operation.
func runOnClient(ctx context.Context, client *xssh.Client, command, cmd string, spec commandSpec) (*ExecResult, error) {
	start := time.Now()
	sess, err := client.NewSession()
	if err != nil {
		return nil, errs.FromError(err)
	}
	defer sess.Close()
	var stdout, stderr bytes.Buffer
	sess.Stdout = &stdout
	sess.Stderr = &stderr
	runErr := sess.Run(cmd)
	exitCode := 0
	if runErr != nil {
		var ee *xssh.ExitError
		if errors.As(runErr, &ee) {
			exitCode = ee.ExitStatus()
		} else {
			if ctx.Err() != nil {
				return nil, errs.FromError(ctx.Err())
			}
			return nil, errs.FromError(runErr)
		}
	}
	out := stdout.String()
	errOut := stderr.String()
	if spec.mask {
		out = MaskLicenseText(out)
		errOut = MaskLicenseText(errOut)
	}
	if spec.secret != "" {
		out = strings.ReplaceAll(out, spec.secret, "***")
		errOut = strings.ReplaceAll(errOut, spec.secret, "***")
	}
	out, _ = truncate(out, 12000)
	errOut, _ = truncate(errOut, 4000)
	res := &ExecResult{Stdout: out, Stderr: errOut, ExitCode: exitCode, DurationMs: time.Since(start).Milliseconds(), Mutating: spec.mutating}
	logbuf.Default().Info("ssh.exec: command=%s exitCode=%d durationMs=%d", command, exitCode, res.DurationMs)
	if exitCode != 0 {
		shortErrOut, _ := truncate(errOut, 500)
		return res, errs.New(errs.CodeCommandFailed,
			fmt.Sprintf("command %s exited with code %d", command, exitCode),
			"the command is not supported or failed on this ESXi version; see details.stderr",
			false,
			map[string]any{"command": command, "exitCode": exitCode, "stderr": shortErrOut})
	}
	return res, nil
}

// Logs tails a whitelisted file from /var/log.
func Logs(ctx context.Context, s *session.Session, file string, lines int) (*LogsResult, []string, error) {
	name := strings.TrimSpace(file)
	if !logFiles[name] {
		return nil, nil, errs.New(errs.CodeInternal, "file is not in the whitelist: "+name, "allowed: vmkernel.log, hostd.log, vobd.log, vmkwarning.log, vmksummary.log, syslog.log, auth.log, shell.log, vpxa.log, fdm.log, esxupdate.log", false, nil)
	}
	if lines <= 0 {
		lines = 100
	}
	if lines > 1000 {
		lines = 1000
	}
	cmd := "tail -n " + strconv.Itoa(lines) + " /var/log/" + name
	start := time.Now()
	client, err := dial(ctx, s, 15*time.Second)
	if err != nil {
		return nil, nil, err
	}
	defer client.Close()
	sess, err := client.NewSession()
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	defer sess.Close()
	var stdout, stderr bytes.Buffer
	sess.Stdout = &stdout
	sess.Stderr = &stderr
	runErr := sess.Run(cmd)
	exitCode := 0
	if runErr != nil {
		var ee *xssh.ExitError
		if errors.As(runErr, &ee) {
			exitCode = ee.ExitStatus()
		} else {
			if ctx.Err() != nil {
				return nil, nil, errs.FromError(ctx.Err())
			}
			return nil, nil, errs.FromError(runErr)
		}
	}
	logbuf.Default().Info("ssh.logs: file=%s lines=%d exitCode=%d durationMs=%d", name, lines, exitCode, time.Since(start).Milliseconds())
	if exitCode != 0 {
		se, _ := truncate(stderr.String(), 500)
		return nil, nil, errs.New(errs.CodeCommandFailed,
			fmt.Sprintf("tail %s exited with code %d", name, exitCode),
			"check that the file exists on the host",
			false,
			map[string]any{"file": name, "exitCode": exitCode, "stderr": errs.SanitizeText(se)})
	}
	text := strings.TrimRight(stdout.String(), "\r\n")
	out := make([]string, 0)
	if text != "" {
		for _, l := range strings.Split(text, "\n") {
			out = append(out, strings.TrimRight(l, "\r"))
		}
	}
	return &LogsResult{Lines: out}, nil, nil
}

// parseBracketProperty parses a "Properties:" line like
// "[ProductName] = VMware ESX Server" into key and value.
func parseBracketProperty(t string) (key, value string, ok bool) {
	if !strings.HasPrefix(t, "[") {
		return "", "", false
	}
	end := strings.Index(t, "]")
	if end <= 1 {
		return "", "", false
	}
	rest := strings.TrimSpace(t[end+1:])
	if !strings.HasPrefix(rest, "=") {
		return "", "", false
	}
	return strings.TrimSpace(t[1:end]), strings.TrimSpace(strings.TrimPrefix(rest, "=")), true
}

// parseLicenseFeature parses a feature property value like
// `vsmp:0 ("Unlimited virtual SMP")` into key and human-readable label.
func parseLicenseFeature(v string) LicenseFeature {
	v = strings.TrimSpace(v)
	key := v
	label := ""
	if i := strings.Index(v, " ("); i > 0 {
		key = strings.TrimSpace(v[:i])
		rest := strings.TrimSpace(v[i+2:])
		if j := strings.LastIndex(rest, ")"); j >= 0 {
			rest = rest[:j]
		}
		label = strings.TrimSpace(rest)
		label = strings.Trim(label, `"`)
	}
	if label == "" {
		label = key
	}
	return LicenseFeature{Key: key, Label: label}
}

// parseLicense parses "vim-cmd vimsvc/license --show" output. Newer ESXi
// releases print properties as "[Key] = Value" lines under "Properties:";
// older ones use "Key: Value" lines. Both formats are supported.
func parseLicense(stdout string) *LicenseInfo {
	info := &LicenseInfo{Features: []LicenseFeature{}}
	for _, line := range strings.Split(stdout, "\n") {
		t := strings.TrimSpace(line)
		if key, value, ok := parseBracketProperty(t); ok {
			switch strings.ToLower(key) {
			case "productname":
				info.ProductName = value
			case "productversion":
				info.ProductVersion = value
			case "count_disabled":
				info.CountDisabled = value
			case "fileversion":
				info.FileVersion = value
			case "feature":
				if f := parseLicenseFeature(value); f.Key != "" {
					info.Features = append(info.Features, f)
				}
			}
			continue
		}
		switch {
		case strings.HasPrefix(t, "vmodl key:"):
			info.VmodlKey = strings.TrimSpace(strings.TrimPrefix(t, "vmodl key:"))
		case strings.HasPrefix(t, "name:"):
			info.Name = strings.TrimSpace(strings.TrimPrefix(t, "name:"))
		case strings.HasPrefix(t, "total:"):
			info.Total = strings.TrimSpace(strings.TrimPrefix(t, "total:"))
		case strings.HasPrefix(t, "used:"):
			info.Used = strings.TrimSpace(strings.TrimPrefix(t, "used:"))
		case strings.HasPrefix(t, "unit:"):
			info.Unit = strings.TrimSpace(strings.TrimPrefix(t, "unit:"))
		case strings.HasPrefix(t, "ProductName:"):
			info.ProductName = strings.TrimSpace(strings.TrimPrefix(t, "ProductName:"))
		case strings.HasPrefix(t, "ProductVersion:"):
			info.ProductVersion = strings.TrimSpace(strings.TrimPrefix(t, "ProductVersion:"))
		case strings.HasPrefix(t, "count_disabled:"):
			info.CountDisabled = strings.TrimSpace(strings.TrimPrefix(t, "count_disabled:"))
		case strings.HasPrefix(t, "FileVersion:"):
			info.FileVersion = strings.TrimSpace(strings.TrimPrefix(t, "FileVersion:"))
		case strings.HasPrefix(t, "feature:"):
			if f := parseLicenseFeature(strings.TrimPrefix(t, "feature:")); f.Key != "" {
				info.Features = append(info.Features, f)
			}
		}
	}
	info.Known = info.VmodlKey != "" || info.Name != ""
	low := strings.ToLower(info.VmodlKey + " " + info.Name)
	info.IsFree = strings.Contains(low, "hypervisor") || strings.Contains(low, "free")
	return info
}

// LicenseSSH reads the license via the read-only vim-cmd command.
func LicenseSSH(ctx context.Context, s *session.Session) (*LicenseInfo, []string, error) {
	res, warnings, err := RunWhitelist(ctx, s, "license.show", nil)
	if err != nil {
		return nil, warnings, err
	}
	info := parseLicense(res.Stdout)
	if !info.Known {
		return nil, warnings, errs.New(errs.CodePropertyNotFound, "could not parse vim-cmd vimsvc/license --show output", "the output format differs on this ESXi version", false, nil)
	}
	return info, warnings, nil
}

// parseAdvancedInt extracts the "Int Value:" field from esxcli advanced output.
func parseAdvancedInt(stdout string) (int64, bool) {
	for _, line := range strings.Split(stdout, "\n") {
		t := strings.TrimSpace(line)
		if strings.HasPrefix(t, "Int Value:") {
			v := strings.TrimSpace(strings.TrimPrefix(t, "Int Value:"))
			if n, err := strconv.ParseInt(v, 10, 64); err == nil {
				return n, true
			}
		}
	}
	return 0, false
}

// Status reports SSH availability, host key fingerprint and shell timeout.
func Status(ctx context.Context, s *session.Session) (*StatusResult, []string, error) {
	warnings := []string{}
	enabled, reachable, qw := QuickStatus(ctx, s)
	warnings = append(warnings, qw...)
	out := &StatusResult{Enabled: enabled, Reachable: reachable}
	if !enabled || !reachable {
		if !enabled {
			warnings = append(warnings, "TSM-SSH service is stopped")
		}
		if !reachable {
			warnings = append(warnings, "TCP port 22 is unreachable")
		}
		return out, warnings, nil
	}
	client, err := dial(ctx, s, 10*time.Second)
	if err != nil {
		code := errs.CodeOf(err)
		if code == errs.CodeSSHHostKeyMismatch || code == errs.CodeCancelled || code == errs.CodeTimeout {
			return nil, warnings, err
		}
		warnings = append(warnings, "SSH handshake failed: "+shortErr(err))
		return out, warnings, nil
	}
	defer client.Close()
	if pin := s.SSHPin(); pin != "" {
		p := pin
		out.HostKeySha256 = &p
	}
	// Reuse the already established connection for the read-only esxcli call
	// instead of opening a second SSH session (one login instead of two).
	cmd, spec, berr := BuildCommand("system.settings.advanced.get", map[string]any{"path": "/UserVars/ESXiShellInteractiveTimeOut"})
	if berr != nil {
		return nil, warnings, berr
	}
	res, rerr := runOnClient(ctx, client, "system.settings.advanced.get", cmd, spec)
	if rerr != nil {
		if code := errs.CodeOf(rerr); code == errs.CodeCancelled || code == errs.CodeTimeout || code == errs.CodeSSHHostKeyMismatch {
			return nil, warnings, rerr
		}
		warnings = append(warnings, "could not read ESXiShellInteractiveTimeOut: "+shortErr(rerr))
		return out, warnings, nil
	}
	if v, ok := parseAdvancedInt(res.Stdout); ok {
		out.ShellTimeoutSec = &v
	} else {
		warnings = append(warnings, "ESXiShellInteractiveTimeOut not found in esxcli output")
	}
	return out, warnings, nil
}

func shortErr(err error) string {
	if err == nil {
		return ""
	}
	s := errs.SanitizeText(err.Error())
	if len(s) > 200 {
		s = s[:200] + "…"
	}
	return s
}

// SortedKeys returns sorted map keys (helper for deterministic output).
func SortedKeys(m map[string]bool) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
