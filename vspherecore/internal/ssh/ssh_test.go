package ssh

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"app.vpod.core/internal/errs"
)

func TestBuildCommandWhitelist(t *testing.T) {
	cases := []struct {
		name   string
		params map[string]any
		want   string
	}{
		{"esxcli.help", nil, "esxcli --help"},
		{"system.version.get", nil, "esxcli system version get"},
		{"system.version.get", map[string]any{"format": "keyvalue"}, "esxcli --formatter=keyvalue system version get"},
		{"network.nic.list", map[string]any{"format": "csv"}, "esxcli --formatter=csv network nic list"},
		{"system.maintenanceMode.get", nil, "esxcli system maintenanceMode get"},
		{"system.account.list", nil, "esxcli system account list"},
		{"system.service.list", nil, "esxcli system service list"},
		{"network.firewall.ruleset.list", nil, "esxcli network firewall ruleset list"},
		{"hardware.ipmi.sdr.list", nil, "esxcli hardware ipmi sdr list"},
		{"system.settings.advanced.get", map[string]any{"path": "/UserVars/ESXiShellTimeOut"}, "esxcli system settings advanced list -o /UserVars/ESXiShellTimeOut"},
		{"license.show", nil, "vim-cmd vimsvc/license --show"},
	}
	for _, tc := range cases {
		got, _, err := BuildCommand(tc.name, tc.params)
		if err != nil {
			t.Fatalf("%s: %v", tc.name, err)
		}
		if got != tc.want {
			t.Fatalf("%s: got %q want %q", tc.name, got, tc.want)
		}
	}
	_, spec, err := BuildCommand("license.show", nil)
	if err != nil || !spec.mask {
		t.Fatalf("license.show must mask output")
	}
}

func TestBuildCommandRejects(t *testing.T) {
	if _, _, err := BuildCommand("rm -rf /", nil); err == nil {
		t.Fatalf("free-form command must be rejected")
	}
	if _, _, err := BuildCommand("system.version.get", map[string]any{"format": "json"}); err == nil {
		t.Fatalf("json format must be rejected")
	}
	if _, _, err := BuildCommand("system.version.get", map[string]any{"format": "yaml"}); err == nil {
		t.Fatalf("unknown format must be rejected")
	}
	if _, _, err := BuildCommand("system.settings.advanced.get", map[string]any{"path": "/Config/HostAgent/maxSessions"}); err == nil {
		t.Fatalf("non-whitelisted path must be rejected")
	}
	if _, _, err := BuildCommand("system.settings.advanced.get", nil); err == nil {
		t.Fatalf("missing path must be rejected")
	}
}

func TestMaskLicenseText(t *testing.T) {
	in := "serial: ABCDE-12345-FGHIJ-67890-KLMNO\nhex: 0123456789abcdef0123"
	out := MaskLicenseText(in)
	if strings.Contains(out, "ABCDE-12345") {
		t.Fatalf("license key leaked: %s", out)
	}
	if strings.Contains(out, "0123456789abcdef") {
		t.Fatalf("long hex leaked: %s", out)
	}
}

func TestParseLicense(t *testing.T) {
	out := `vmodl key: esx.enterprisePlus.cpuPackage
name: VMware vSphere 6 Enterprise Plus
total: 0
used: 1
unit: cpuPackage
`
	info := parseLicense(out)
	if !info.Known || info.IsFree {
		t.Fatalf("unexpected: %+v", info)
	}
	if info.VmodlKey != "esx.enterprisePlus.cpuPackage" || info.Name != "VMware vSphere 6 Enterprise Plus" {
		t.Fatalf("unexpected fields: %+v", info)
	}
	free := parseLicense("vmodl key: esx.hypervisor.cpuPackage\nname: VMware vSphere Hypervisor\n")
	if !free.IsFree || !free.Known {
		t.Fatalf("free license not detected: %+v", free)
	}

	// ESXi 6.7 prints properties as "[Key] = Value" lines under "Properties:".
	props := `   serial: ****-****-****-****-****
   vmodl key: esx.enterprisePlus.cpuPackage
   name: VMware vSphere 6 Enterprise Plus
   total: 0
   used: 1
   unit: cpuPackage
   Properties:
     [ProductName] = VMware ESX Server
     [ProductVersion] = 6.0
     [count_disabled] = This license is unlimited
     [feature] = vsmp:0 ("Unlimited virtual SMP")
     [feature] = vimapi ("vSphere API")
     [FileVersion] = 6.7.2.1
     [Localized] = <Not supported>
`
	detailed := parseLicense(props)
	if detailed.ProductName != "VMware ESX Server" || detailed.ProductVersion != "6.0" {
		t.Fatalf("product fields not parsed: %+v", detailed)
	}
	if detailed.CountDisabled != "This license is unlimited" || detailed.FileVersion != "6.7.2.1" {
		t.Fatalf("property fields not parsed: %+v", detailed)
	}
	if len(detailed.Features) != 2 {
		t.Fatalf("expected 2 features, got %+v", detailed.Features)
	}
	if detailed.Features[0].Key != "vsmp:0" || detailed.Features[0].Label != "Unlimited virtual SMP" {
		t.Fatalf("unexpected feature[0]: %+v", detailed.Features[0])
	}
	if detailed.Features[1].Key != "vimapi" || detailed.Features[1].Label != "vSphere API" {
		t.Fatalf("unexpected feature[1]: %+v", detailed.Features[1])
	}
}

func TestParseAdvancedInt(t *testing.T) {
	v, ok := parseAdvancedInt("   Path: /UserVars/ESXiShellInteractiveTimeOut\n   Int Value: 0\n")
	if !ok || v != 0 {
		t.Fatalf("got %d ok=%v", v, ok)
	}
	if _, ok := parseAdvancedInt("no value here"); ok {
		t.Fatalf("expected not found")
	}
}

func TestLogsRejectsNonWhitelistedFile(t *testing.T) {
	_, _, err := Logs(context.Background(), nil, "../../etc/passwd", 10)
	if err == nil {
		t.Fatalf("expected whitelist error")
	}
	if errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("code: %s", errs.CodeOf(err))
	}
	if !logFiles["vmkernel.log"] {
		t.Fatalf("vmkernel.log must be whitelisted")
	}
}

func TestBuildCommandMutatingWhitelist(t *testing.T) {
	cases := []struct {
		name     string
		params   map[string]any
		want     string
		mutating bool
		long     bool
		secret   string
	}{
		{"system.service.set", map[string]any{"id": "TSM-SSH", "enabled": true}, "esxcli system service set --id=TSM-SSH --enabled=true", true, false, ""},
		{"system.service.set", map[string]any{"id": "ntpd", "enabled": "false"}, "esxcli system service set --id=ntpd --enabled=false", true, false, ""},
		{"system.shutdown.reboot", map[string]any{"delay": float64(10), "reason": "planned reboot"}, `esxcli system shutdown reboot -d 10 -r "planned reboot"`, true, false, ""},
		{"system.shutdown.poweroff", map[string]any{"delay": "60", "reason": "test-1"}, `esxcli system shutdown poweroff -d 60 -r "test-1"`, true, false, ""},
		{"system.maintenance.enter", nil, "vim-cmd hostsvc/maintenance_mode_enter", true, false, ""},
		{"system.maintenance.exit", nil, "vim-cmd hostsvc/maintenance_mode_exit", true, false, ""},
		{"network.firewall.ruleset.set", map[string]any{"id": "sshServer", "allowed": false}, "esxcli network firewall ruleset set --ruleset-id=sshServer --allowed=false", true, false, ""},
		{"network.vswitch.add", map[string]any{"name": "vSwitch1"}, "esxcli network vswitch standard add --vswitch-name=vSwitch1", true, false, ""},
		{"network.vswitch.add", map[string]any{"name": "vSwitch1", "mtu": float64(9000)}, "esxcli network vswitch standard add --vswitch-name=vSwitch1 --mtu=9000", true, false, ""},
		{"network.portgroup.add", map[string]any{"name": "PG1", "vswitch": "vSwitch0", "vlan": float64(100)}, "esxcli network vswitch standard portgroup add --portgroup-name=PG1 --vswitch-name=vSwitch0 --vlan-id=100", true, false, ""},
		{"network.portgroup.add", map[string]any{"name": "PG1", "vswitch": "vSwitch0"}, "esxcli network vswitch standard portgroup add --portgroup-name=PG1 --vswitch-name=vSwitch0", true, false, ""},
		{"network.ip.dns.add", map[string]any{"server": "8.8.8.8"}, "esxcli network ip dns server add --server=8.8.8.8", true, false, ""},
		{"network.ip.dns.remove", map[string]any{"server": "2001:4860:4860::8888"}, "esxcli network ip dns server remove --server=2001:4860:4860::8888", true, false, ""},
		{"system.hostname.set", map[string]any{"host": "esxi01", "domain": "example.com"}, "esxcli system hostname set --host=esxi01 --domain=example.com", true, false, ""},
		{"system.ntp.set", map[string]any{"enabled": true}, "esxcli system ntp set --enabled=true", true, false, ""},
		{"system.ntp.server.add", map[string]any{"server": "pool.ntp.org"}, "esxcli system ntp server add --server=pool.ntp.org", true, false, ""},
		{"system.ntp.server.add", map[string]any{"server": "192.0.2.1"}, "esxcli system ntp server add --server=192.0.2.1", true, false, ""},
		{"system.account.add", map[string]any{"id": "vpoduser", "password": "Secret123!", "description": "vPod admin"}, `esxcli system account add -i vpoduser -p Secret123! -c "vPod admin" -d "vPod admin"`, true, false, "Secret123!"},
		{"system.settings.advanced.set", map[string]any{"path": "/UserVars/ESXiShellTimeOut", "value": float64(600)}, "esxcli system settings advanced set -o /UserVars/ESXiShellTimeOut -i 600", true, false, ""},
		{"storage.core.adapter.rescan", nil, "esxcli storage core adapter rescan --all", true, false, ""},
		{"system.snmp.set", map[string]any{"enabled": false}, "esxcli system snmp set --enable=false", true, false, ""},
		{"system.support.bundle", nil, "vm-support", true, true, ""},
	}
	for _, tc := range cases {
		got, spec, err := BuildCommand(tc.name, tc.params)
		if err != nil {
			t.Fatalf("%s: %v", tc.name, err)
		}
		if got != tc.want {
			t.Fatalf("%s: got %q want %q", tc.name, got, tc.want)
		}
		if spec.mutating != tc.mutating {
			t.Fatalf("%s: mutating=%v want %v", tc.name, spec.mutating, tc.mutating)
		}
		if spec.long != tc.long {
			t.Fatalf("%s: long=%v want %v", tc.name, spec.long, tc.long)
		}
		if spec.secret != tc.secret {
			t.Fatalf("%s: secret mismatch", tc.name)
		}
	}
	// Пароль не должен попадать в текст ошибки валидации.
	_, _, err := BuildCommand("system.account.add", map[string]any{"id": "vpoduser", "password": "Bad Pass;word", "description": "x"})
	if err == nil {
		t.Fatalf("invalid password must be rejected")
	}
	if strings.Contains(err.Error(), "Bad Pass;word") {
		t.Fatalf("password leaked in error: %v", err)
	}
}

func TestBuildCommandMutatingRejects(t *testing.T) {
	cases := []struct {
		name   string
		params map[string]any
	}{
		{"system.service.set", map[string]any{"id": "evil", "enabled": true}},
		{"system.service.set", map[string]any{"id": "TSM-SSH"}},
		{"system.service.set", map[string]any{"id": "TSM-SSH", "enabled": "maybe"}},
		{"system.shutdown.reboot", map[string]any{"delay": float64(4), "reason": "x"}},
		{"system.shutdown.reboot", map[string]any{"delay": float64(601), "reason": "x"}},
		{"system.shutdown.reboot", map[string]any{"delay": float64(10), "reason": ""}},
		{"system.shutdown.reboot", map[string]any{"delay": float64(10), "reason": `bad"; rm -rf /`}},
		{"system.shutdown.poweroff", map[string]any{"reason": "x"}},
		{"network.firewall.ruleset.set", map[string]any{"id": "bad id", "allowed": true}},
		{"network.firewall.ruleset.set", map[string]any{"id": "sshServer"}},
		{"network.vswitch.add", map[string]any{"name": "bad name"}},
		{"network.vswitch.add", map[string]any{"name": "vSwitch1", "mtu": float64(1499)}},
		{"network.portgroup.add", map[string]any{"name": "PG1", "vswitch": "vSwitch0", "vlan": float64(4095)}},
		{"network.portgroup.add", map[string]any{"name": "PG1", "vswitch": "bad switch"}},
		{"network.ip.dns.add", map[string]any{"server": "not-an-ip"}},
		{"network.ip.dns.remove", map[string]any{"server": "1.2.3.4; reboot"}},
		{"system.hostname.set", map[string]any{"host": "bad host", "domain": "example.com"}},
		{"system.hostname.set", map[string]any{"host": "esxi", "domain": "bad domain"}},
		{"system.ntp.set", map[string]any{}},
		{"system.ntp.server.add", map[string]any{"server": "bad server!"}},
		{"system.account.add", map[string]any{"id": "bad id", "password": "Secret123!", "description": "x"}},
		{"system.account.add", map[string]any{"id": "vpoduser", "password": "", "description": "x"}},
		{"system.account.add", map[string]any{"id": "vpoduser", "password": "Secret123!", "description": `bad"quote`}},
		{"system.settings.advanced.set", map[string]any{"path": "relative/path", "value": float64(1)}},
		{"system.settings.advanced.set", map[string]any{"path": "/UserVars/../etc", "value": float64(1)}},
		{"system.settings.advanced.set", map[string]any{"path": "/UserVars/ESXiShellTimeOut", "value": "not-int"}},
		{"system.settings.advanced.set", map[string]any{"path": "/UserVars/ESXiShellTimeOut"}},
		{"system.snmp.set", map[string]any{}},
	}
	for _, tc := range cases {
		if cmd, _, err := BuildCommand(tc.name, tc.params); err == nil {
			t.Errorf("%s %v must be rejected, got %q", tc.name, tc.params, cmd)
		}
	}
}

func TestExecResultHasMutatingField(t *testing.T) {
	res := &ExecResult{Stdout: "ok", ExitCode: 0, Mutating: true}
	b, err := json.Marshal(res)
	if err != nil {
		t.Fatalf("marshal: %v", err)
	}
	if !strings.Contains(string(b), `"mutating":true`) {
		t.Fatalf("mutating field is missing: %s", b)
	}
}
