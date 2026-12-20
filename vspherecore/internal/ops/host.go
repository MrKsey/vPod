package ops

import (
	"context"
	"fmt"
	"net"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/vim25/methods"
	"github.com/vmware/govmomi/vim25/mo"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/compat"
	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
	"app.vpod.core/internal/ssh"
)

var reTarget = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9.:-]{0,253}[A-Za-z0-9])?$`)

func retrieveHost(ctx context.Context, s *session.Session, paths []string) (*mo.HostSystem, error) {
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, err
	}
	var h mo.HostSystem
	if err := s.PC.RetrieveOne(ctx, ref, paths, &h); err != nil {
		return nil, errs.FromError(err)
	}
	return &h, nil
}

func poweredOnVMWarnings(ctx context.Context, s *session.Session, vmRefs []types.ManagedObjectReference) ([]string, error) {
	warnings := []string{}
	for _, ref := range vmRefs {
		var vm mo.VirtualMachine
		if err := s.PC.RetrieveOne(ctx, ref, []string{"name", "runtime.powerState"}, &vm); err != nil {
			if errs.CodeOf(err) == errs.CodeCancelled || errs.CodeOf(err) == errs.CodeTimeout {
				return nil, errs.FromError(err)
			}
			continue
		}
		if vm.Runtime.PowerState == types.VirtualMachinePowerStatePoweredOn {
			name := vm.Name
			if name == "" {
				name = ref.Value
			}
			warnings = append(warnings, fmt.Sprintf("VM %s (%s) is powered on", name, ref.Value))
		}
	}
	return warnings, nil
}

func checkMaintenanceMode(h *mo.HostSystem) error {
	if !h.Runtime.InMaintenanceMode {
		return errs.New(errs.CodeTaskFailed,
			"host is not in maintenance mode",
			"enter maintenance mode first",
			false,
			map[string]any{"inMaintenanceMode": false})
	}
	return nil
}

// HostOpReboot перезагружает хост (только из maintenance mode).
func HostOpReboot(ctx context.Context, s *session.Session, confirm bool, reason string) (*TaskResult, []string, error) {
	if err := requireConfirm(confirm, "reboot the host"); err != nil {
		return nil, nil, err
	}
	_ = strings.TrimSpace(reason)
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, nil, err
	}
	h, err := retrieveHost(ctx, s, []string{"runtime", "vm"})
	if err != nil {
		return nil, nil, err
	}
	if err := checkMaintenanceMode(h); err != nil {
		return nil, nil, err
	}
	warnings, werr := poweredOnVMWarnings(ctx, s, h.Vm)
	if werr != nil {
		return nil, nil, werr
	}
	start := time.Now()
	res, err := methods.RebootHost_Task(ctx, s.Vim, &types.RebootHost_Task{This: ref, Force: false})
	if err != nil {
		return nil, warnings, errs.FromError(err)
	}
	out, werr := waitTask(ctx, object.NewTask(s.Vim, res.Returnval), start)
	if werr != nil {
		return nil, warnings, werr
	}
	return out, warnings, nil
}

// HostOpShutdown выключает хост (только из maintenance mode).
func HostOpShutdown(ctx context.Context, s *session.Session, confirm bool) (*TaskResult, []string, error) {
	if err := requireConfirm(confirm, "shut down the host"); err != nil {
		return nil, nil, err
	}
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, nil, err
	}
	h, err := retrieveHost(ctx, s, []string{"runtime", "vm"})
	if err != nil {
		return nil, nil, err
	}
	if err := checkMaintenanceMode(h); err != nil {
		return nil, nil, err
	}
	warnings, werr := poweredOnVMWarnings(ctx, s, h.Vm)
	if werr != nil {
		return nil, nil, werr
	}
	start := time.Now()
	res, err := methods.ShutdownHost_Task(ctx, s.Vim, &types.ShutdownHost_Task{This: ref, Force: false})
	if err != nil {
		return nil, warnings, errs.FromError(err)
	}
	out, werr := waitTask(ctx, object.NewTask(s.Vim, res.Returnval), start)
	if werr != nil {
		return nil, warnings, werr
	}
	return out, warnings, nil
}

// HostMaintenanceEnter переводит хост в режим обслуживания.
func HostMaintenanceEnter(ctx context.Context, s *session.Session, timeoutSec int32) (*TaskResult, []string, error) {
	if timeoutSec < 0 {
		timeoutSec = 0
	}
	if timeoutSec > 3600 {
		timeoutSec = 3600
	}
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, nil, err
	}
	h, err := retrieveHost(ctx, s, []string{"vm"})
	if err != nil {
		return nil, nil, err
	}
	warnings, werr := poweredOnVMWarnings(ctx, s, h.Vm)
	if werr != nil {
		return nil, nil, werr
	}
	hostObj := object.NewHostSystem(s.Vim, ref)
	start := time.Now()
	t, err := hostObj.EnterMaintenanceMode(ctx, timeoutSec, false, nil)
	if err != nil {
		return nil, warnings, errs.FromError(err)
	}
	out, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, warnings, werr
	}
	return out, warnings, nil
}

// HostMaintenanceExit выводит хост из режима обслуживания.
func HostMaintenanceExit(ctx context.Context, s *session.Session) (*TaskResult, []string, error) {
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, nil, err
	}
	hostObj := object.NewHostSystem(s.Vim, ref)
	start := time.Now()
	t, err := hostObj.ExitMaintenanceMode(ctx, 0)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	out, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return out, []string{}, nil
}

// HostServiceInfo — одна служба хоста.
type HostServiceInfo struct {
	ID       string `json:"id"`
	Label    string `json:"label"`
	Running  bool   `json:"running"`
	Policy   string `json:"policy"`
	Required bool   `json:"required"`
}

// HostServiceListResult — данные host.service.list.
type HostServiceListResult struct {
	Services []HostServiceInfo `json:"services"`
}

// HostServiceList возвращает список служб хоста через SOAP.
func HostServiceList(ctx context.Context, s *session.Session) (*HostServiceListResult, []string, error) {
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.ServiceSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host service system is unavailable", "the host did not report configManager.serviceSystem", false, nil)
	}
	svcSys := object.NewHostServiceSystem(s.Vim, *h.ConfigManager.ServiceSystem)
	services, err := svcSys.Service(ctx)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	out := make([]HostServiceInfo, 0, len(services))
	for _, svc := range services {
		out = append(out, HostServiceInfo{
			ID:       svc.Key,
			Label:    svc.Label,
			Running:  svc.Running,
			Policy:   string(svc.Policy),
			Required: svc.Required,
		})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return &HostServiceListResult{Services: out}, []string{}, nil
}

// HostServiceSetResult — результат host.service.set.
type HostServiceSetResult struct {
	ID      string `json:"id"`
	Running bool   `json:"running"`
}

// HostServiceSet включает или выключает службу хоста.
func HostServiceSet(ctx context.Context, s *session.Session, id string, enabled bool) (*HostServiceSetResult, []string, error) {
	serviceID, err := validateServiceID(id)
	if err != nil {
		return nil, nil, err
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.ServiceSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host service system is unavailable", "the host did not report configManager.serviceSystem", false, nil)
	}
	svcSys := object.NewHostServiceSystem(s.Vim, *h.ConfigManager.ServiceSystem)
	services, err := svcSys.Service(ctx)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	found := false
	for _, svc := range services {
		if svc.Key == serviceID {
			found = true
			break
		}
	}
	if !found {
		return nil, nil, errs.New(errs.CodePropertyNotFound, "service is not found: "+serviceID, "allowed: TSM-SSH, TSM, ntpd, snmpd, hostd, vpxa, DCUI", false, map[string]any{"id": serviceID})
	}
	if enabled {
		if err := svcSys.Start(ctx, serviceID); err != nil {
			return nil, nil, errs.FromError(err)
		}
	} else {
		if err := svcSys.Stop(ctx, serviceID); err != nil {
			return nil, nil, errs.FromError(err)
		}
	}
	running := enabled
	if updated, qerr := svcSys.Service(ctx); qerr == nil {
		for _, svc := range updated {
			if svc.Key == serviceID {
				running = svc.Running
				break
			}
		}
	}
	return &HostServiceSetResult{ID: serviceID, Running: running}, []string{}, nil
}

// HostFirewallSetRuleset меняет разрешённые адреса правил файрвола.
func HostFirewallSetRuleset(ctx context.Context, s *session.Session, id string, allowed bool) (map[string]any, []string, error) {
	rulesetID, err := validateRegexID(id, "firewall ruleset id", reServiceID)
	if err != nil {
		return nil, nil, err
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.FirewallSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host firewall system is unavailable", "the host did not report configManager.firewallSystem", false, nil)
	}
	req := &types.UpdateRuleset{
		This: *h.ConfigManager.FirewallSystem,
		Id:   rulesetID,
		Spec: types.HostFirewallRulesetRulesetSpec{
			AllowedHosts: types.HostFirewallRulesetIpList{AllIp: allowed},
		},
	}
	if _, err := methods.UpdateRuleset(ctx, s.Vim, req); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{"id": rulesetID, "allowed": allowed}, []string{}, nil
}

// HostNetworkAddVSwitch создаёт стандартный виртуальный коммутатор.
func HostNetworkAddVSwitch(ctx context.Context, s *session.Session, name string) (map[string]any, []string, error) {
	vswitchName, err := validateRegexID(name, "vSwitch name", reServiceID)
	if err != nil {
		return nil, nil, err
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.NetworkSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host network system is unavailable", "the host did not report configManager.networkSystem", false, nil)
	}
	ns := object.NewHostNetworkSystem(s.Vim, *h.ConfigManager.NetworkSystem)
	if err := ns.AddVirtualSwitch(ctx, vswitchName, nil); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

// HostNetworkAddPortgroup создаёт порт-группу на стандартном vSwitch.
func HostNetworkAddPortgroup(ctx context.Context, s *session.Session, name, vswitch string, vlanID int32) (map[string]any, []string, error) {
	pgName, err := validateRegexID(name, "portgroup name", reServiceID)
	if err != nil {
		return nil, nil, err
	}
	vsName, err := validateRegexID(vswitch, "vSwitch name", reServiceID)
	if err != nil {
		return nil, nil, err
	}
	if vlanID < 0 || vlanID > 4094 {
		return nil, nil, errs.New(errs.CodeInternal, "vlanId is out of range", "allowed: 0..4094", false, nil)
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.NetworkSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host network system is unavailable", "the host did not report configManager.networkSystem", false, nil)
	}
	ns := object.NewHostNetworkSystem(s.Vim, *h.ConfigManager.NetworkSystem)
	spec := types.HostPortGroupSpec{
		Name:        pgName,
		VswitchName: vsName,
		VlanId:      vlanID,
		Policy:      types.HostNetworkPolicy{},
	}
	if err := ns.AddPortGroup(ctx, spec); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

func validateDNSServers(servers []string) ([]string, error) {
	if len(servers) > 8 {
		return nil, errs.New(errs.CodeInternal, "too many DNS servers", "at most 8 servers are allowed", false, nil)
	}
	out := make([]string, 0, len(servers))
	for _, srv := range servers {
		v := strings.TrimSpace(srv)
		if v == "" {
			return nil, errs.New(errs.CodeInternal, "DNS server address is empty", "provide an IPv4 or IPv6 address", false, nil)
		}
		if net.ParseIP(v) == nil {
			return nil, errs.New(errs.CodeInternal, "invalid DNS server address: "+v, "provide an IPv4 or IPv6 address", false, nil)
		}
		out = append(out, v)
	}
	return out, nil
}

// HostNetworkSetDns обновляет имя хоста, домен и DNS-серверы.
func HostNetworkSetDns(ctx context.Context, s *session.Session, hostName, domainName string, servers []string) (map[string]any, []string, error) {
	hostName = strings.TrimSpace(hostName)
	domainName = strings.TrimSpace(domainName)
	if hostName != "" {
		v, err := validateHostName(hostName)
		if err != nil {
			return nil, nil, err
		}
		hostName = v
	}
	if domainName != "" {
		v, err := validateDomainName(domainName)
		if err != nil {
			return nil, nil, err
		}
		domainName = v
	}
	dnsServers, err := validateDNSServers(servers)
	if err != nil {
		return nil, nil, err
	}
	if hostName == "" && domainName == "" && len(dnsServers) == 0 {
		return nil, nil, errs.New(errs.CodeInternal, "no DNS settings provided", "set hostName, domainName or servers", false, nil)
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.NetworkSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host network system is unavailable", "the host did not report configManager.networkSystem", false, nil)
	}
	ns := object.NewHostNetworkSystem(s.Vim, *h.ConfigManager.NetworkSystem)
	cfg := &types.HostDnsConfig{
		Dhcp:       false,
		HostName:   hostName,
		DomainName: domainName,
		Address:    dnsServers,
	}
	if err := ns.UpdateDnsConfig(ctx, cfg); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

func validateNTPServers(servers []string) ([]string, error) {
	if len(servers) > 8 {
		return nil, errs.New(errs.CodeInternal, "too many NTP servers", "at most 8 servers are allowed", false, nil)
	}
	out := make([]string, 0, len(servers))
	for _, srv := range servers {
		v := strings.TrimSpace(srv)
		if v == "" {
			return nil, errs.New(errs.CodeInternal, "NTP server is empty", "provide an IP address or hostname", false, nil)
		}
		if net.ParseIP(v) == nil && !reDomainName.MatchString(v) {
			return nil, errs.New(errs.CodeInternal, "invalid NTP server: "+v, "provide an IP address or hostname", false, nil)
		}
		out = append(out, v)
	}
	return out, nil
}

// HostNtpInfo — данные host.datetime.get: текущая конфигурация NTP хоста.
type HostNtpInfo struct {
	// Enabled — фактическое состояние NTP: HostDateTimeInfo.Enabled (ESXi 7.0.3+),
	// а на более старых версиях — состояние службы ntpd.
	Enabled             *bool    `json:"enabled"`
	NtpdRunning         *bool    `json:"ntpdRunning"`
	Servers             []string `json:"servers"`
	TimeZone            string   `json:"timeZone"`
	SystemClockProtocol string   `json:"systemClockProtocol"`
}

// HostDatetimeGet читает текущую конфигурацию NTP хоста (read-only).
func HostDatetimeGet(ctx context.Context, s *session.Session) (*HostNtpInfo, []string, error) {
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	out := &HostNtpInfo{Servers: []string{}}
	if h.ConfigManager.DateTimeSystem != nil {
		var dts mo.HostDateTimeSystem
		if err := s.PC.RetrieveOne(ctx, *h.ConfigManager.DateTimeSystem, []string{"dateTimeInfo"}, &dts); err != nil {
			return nil, nil, errs.FromError(err)
		}
		info := dts.DateTimeInfo
		out.Enabled = info.Enabled
		out.TimeZone = info.TimeZone.Name
		if out.TimeZone == "" {
			out.TimeZone = info.TimeZone.Key
		}
		out.SystemClockProtocol = info.SystemClockProtocol
		if info.NtpConfig != nil {
			for _, srv := range info.NtpConfig.Server {
				if v := strings.TrimSpace(srv); v != "" {
					out.Servers = append(out.Servers, v)
				}
			}
		}
	}
	// Служба ntpd — фактическое состояние NTP на ESXi < 7.0.3 (и в Host Client).
	if h.ConfigManager.ServiceSystem != nil {
		svcSys := object.NewHostServiceSystem(s.Vim, *h.ConfigManager.ServiceSystem)
		if services, serr := svcSys.Service(ctx); serr == nil {
			for _, svc := range services {
				if svc.Key == "ntpd" {
					running := svc.Running
					out.NtpdRunning = &running
					break
				}
			}
		}
	}
	if out.Enabled == nil {
		out.Enabled = out.NtpdRunning
	}
	return out, []string{}, nil
}

// HostSnmpTargetInfo — получатель SNMP-ловушек (без community).
type HostSnmpTargetInfo struct {
	HostName string `json:"hostName"`
	Port     int32  `json:"port"`
}

// HostSnmpInfo — данные host.snmp.get: текущая конфигурация SNMP хоста.
type HostSnmpInfo struct {
	Enabled             bool                 `json:"enabled"`
	Port                int32                `json:"port"`
	ReadOnlyCommunities []string             `json:"readOnlyCommunities"`
	TrapTargets         []HostSnmpTargetInfo `json:"trapTargets"`
}

// HostSnmpGet читает текущую конфигурацию SNMP хоста (read-only).
func HostSnmpGet(ctx context.Context, s *session.Session) (*HostSnmpInfo, []string, error) {
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	ref := h.ConfigManager.SnmpSystem
	if ref == nil {
		ref = s.Vim.ServiceContent.SnmpSystem
	}
	if ref == nil || ref.Value == "" {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host SNMP system is unavailable", "the host did not report configManager.snmpSystem", false, nil)
	}
	var snmpMO mo.HostSnmpSystem
	if err := s.PC.RetrieveOne(ctx, *ref, []string{"configuration"}, &snmpMO); err != nil {
		return nil, nil, errs.FromError(err)
	}
	cfg := snmpMO.Configuration
	out := &HostSnmpInfo{
		Port:                cfg.Port,
		ReadOnlyCommunities: []string{},
		TrapTargets:         []HostSnmpTargetInfo{},
	}
	if out.Port == 0 {
		out.Port = 161
	}
	if cfg.Enabled != nil {
		out.Enabled = *cfg.Enabled
	}
	out.ReadOnlyCommunities = append(out.ReadOnlyCommunities, cfg.ReadOnlyCommunities...)
	for _, t := range cfg.TrapTargets {
		out.TrapTargets = append(out.TrapTargets, HostSnmpTargetInfo{HostName: t.HostName, Port: t.Port})
	}
	return out, []string{}, nil
}

// HostFirewallRulesetInfo — одно правило файрвола хоста.
type HostFirewallRulesetInfo struct {
	Key         string   `json:"key"`
	Label       string   `json:"label"`
	Enabled     bool     `json:"enabled"`
	Required    bool     `json:"required"`
	AllIP       bool     `json:"allIp"`
	IPAddresses []string `json:"ipAddresses"`
	Networks    []string `json:"networks"`
}

// HostFirewallInfo — данные host.firewall.get: текущая конфигурация файрвола.
type HostFirewallInfo struct {
	IncomingBlocked bool                      `json:"incomingBlocked"`
	OutgoingBlocked bool                      `json:"outgoingBlocked"`
	Rulesets        []HostFirewallRulesetInfo `json:"rulesets"`
}

// HostFirewallGet читает текущую конфигурацию файрвола хоста (read-only).
func HostFirewallGet(ctx context.Context, s *session.Session) (*HostFirewallInfo, []string, error) {
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.FirewallSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host firewall system is unavailable", "the host did not report configManager.firewallSystem", false, nil)
	}
	var fw mo.HostFirewallSystem
	if err := s.PC.RetrieveOne(ctx, *h.ConfigManager.FirewallSystem, []string{"firewallInfo"}, &fw); err != nil {
		return nil, nil, errs.FromError(err)
	}
	out := &HostFirewallInfo{Rulesets: []HostFirewallRulesetInfo{}}
	if fw.FirewallInfo == nil {
		return out, []string{}, nil
	}
	if fw.FirewallInfo.DefaultPolicy.IncomingBlocked != nil {
		out.IncomingBlocked = *fw.FirewallInfo.DefaultPolicy.IncomingBlocked
	}
	if fw.FirewallInfo.DefaultPolicy.OutgoingBlocked != nil {
		out.OutgoingBlocked = *fw.FirewallInfo.DefaultPolicy.OutgoingBlocked
	}
	for _, rs := range fw.FirewallInfo.Ruleset {
		item := HostFirewallRulesetInfo{
			Key:         rs.Key,
			Label:       rs.Label,
			Enabled:     rs.Enabled,
			Required:    rs.Required,
			IPAddresses: []string{},
			Networks:    []string{},
		}
		if rs.AllowedHosts != nil {
			item.AllIP = rs.AllowedHosts.AllIp
			item.IPAddresses = append(item.IPAddresses, rs.AllowedHosts.IpAddress...)
			for _, n := range rs.AllowedHosts.IpNetwork {
				item.Networks = append(item.Networks, n.Network+"/"+strconv.Itoa(int(n.PrefixLength)))
			}
		}
		out.Rulesets = append(out.Rulesets, item)
	}
	sort.Slice(out.Rulesets, func(i, j int) bool { return out.Rulesets[i].Key < out.Rulesets[j].Key })
	return out, []string{}, nil
}

// HostDatetimeSetNtp включает/выключает NTP и задаёт серверы.
func HostDatetimeSetNtp(ctx context.Context, s *session.Session, enabled bool, servers []string) (map[string]any, []string, error) {
	ntpServers, err := validateNTPServers(servers)
	if err != nil {
		return nil, nil, err
	}
	if enabled && len(ntpServers) == 0 {
		return nil, nil, errs.New(errs.CodeInternal, "at least one NTP server is required", "specify servers when enabling NTP", false, nil)
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.DateTimeSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host date time system is unavailable", "the host did not report configManager.dateTimeSystem", false, nil)
	}
	cfg := types.HostDateTimeConfig{
		NtpConfig: &types.HostNtpConfig{Server: ntpServers},
	}
	if compat.Supported(s.ApiVersion, "HostDateTimeSystem.UpdateDateTimeConfig.Enabled") {
		en := enabled
		cfg.Enabled = &en
	} else if !enabled {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion,
			"NTP enable flag is not supported by this host API version",
			"use the SSH command system.ntp.set or the Host Client",
			false,
			map[string]any{"apiVersion": s.ApiVersion})
	}
	dts := object.NewHostDateTimeSystem(s.Vim, *h.ConfigManager.DateTimeSystem)
	if err := dts.UpdateConfig(ctx, cfg); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

// HostAccountAdd создаёт локального пользователя хоста.
// Пароль не должен попадать в ошибки, предупреждения и логи.
func HostAccountAdd(ctx context.Context, s *session.Session, id, password, description string) (map[string]any, []string, error) {
	accountID, err := validateRegexID(id, "account id", reAccountID)
	if err != nil {
		return nil, nil, err
	}
	if password == "" {
		return nil, nil, errs.New(errs.CodeInternal, "password is empty", "provide a non-empty password", false, nil)
	}
	if len(password) > 256 {
		return nil, nil, errs.New(errs.CodeInternal, "password is too long", "the password must be at most 256 characters", false, nil)
	}
	if len(description) > 256 {
		description = description[:256]
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	ref := h.ConfigManager.AccountManager
	if ref == nil {
		ref = s.Vim.ServiceContent.AccountManager
	}
	if ref == nil || ref.Value == "" {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host account manager is unavailable", "the host did not report configManager.accountManager", false, nil)
	}
	mgr := object.NewHostAccountManager(s.Vim, *ref)
	spec := &types.HostAccountSpec{Id: accountID, Password: password, Description: description}
	if err := mgr.Create(ctx, spec); err != nil {
		e := errs.FromError(err)
		if e != nil {
			e.Message = strings.ReplaceAll(e.Message, password, "***")
			e.Hint = strings.ReplaceAll(e.Hint, password, "***")
		}
		return nil, nil, e
	}
	return map[string]any{}, []string{}, nil
}

// HostLockdownSet меняет режим блокировки хоста.
func HostLockdownSet(ctx context.Context, s *session.Session, mode string) (map[string]any, []string, error) {
	m := strings.TrimSpace(mode)
	switch m {
	case string(types.HostLockdownModeLockdownDisabled),
		string(types.HostLockdownModeLockdownNormal),
		string(types.HostLockdownModeLockdownStrict):
	default:
		return nil, nil, errs.New(errs.CodeInternal, "invalid lockdown mode: "+m, "allowed: lockdownDisabled, lockdownNormal, lockdownStrict", false, nil)
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.HostAccessManager == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host access manager is unavailable", "lockdown mode is not supported by this host", false, nil)
	}
	req := &types.ChangeLockdownMode{This: *h.ConfigManager.HostAccessManager, Mode: types.HostLockdownMode(m)}
	if _, err := methods.ChangeLockdownMode(ctx, s.Vim, req); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

// HostOptionSet меняет расширенный параметр хоста.
func HostOptionSet(ctx context.Context, s *session.Session, name, value string) (map[string]any, []string, error) {
	optName := strings.TrimSpace(name)
	if !reOptionName.MatchString(optName) {
		return nil, nil, errs.New(errs.CodeInternal, "invalid option name", "allowed characters: letters, digits, '.', '_', '/', up to 128 chars", false, nil)
	}
	if len(value) > 1024 {
		return nil, nil, errs.New(errs.CodeInternal, "option value is too long", "the value must be at most 1024 characters", false, nil)
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.AdvancedOption == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host advanced option manager is unavailable", "the host did not report configManager.advancedOption", false, nil)
	}
	om := object.NewOptionManager(s.Vim, *h.ConfigManager.AdvancedOption)
	if err := om.Update(ctx, []types.BaseOptionValue{&types.OptionValue{Key: optName, Value: value}}); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

// HostStorageRescan пересканирует адаптеры и VMFS хоста.
func HostStorageRescan(ctx context.Context, s *session.Session) (map[string]any, []string, error) {
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	if h.ConfigManager.StorageSystem == nil {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host storage system is unavailable", "the host did not report configManager.storageSystem", false, nil)
	}
	ss := object.NewHostStorageSystem(s.Vim, *h.ConfigManager.StorageSystem)
	if err := ss.RescanAllHba(ctx); err != nil {
		return nil, nil, errs.FromError(err)
	}
	if err := ss.RescanVmfs(ctx); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

// HostSnmpSet включает/выключает SNMP и задаёт адрес получателя ловушек.
func HostSnmpSet(ctx context.Context, s *session.Session, enabled bool, target string) (map[string]any, []string, error) {
	target = strings.TrimSpace(target)
	if target != "" && net.ParseIP(target) == nil && !reTarget.MatchString(target) {
		return nil, nil, errs.New(errs.CodeInternal, "invalid SNMP target: "+target, "provide an IPv4 address or hostname", false, nil)
	}
	h, err := retrieveHost(ctx, s, []string{"configManager"})
	if err != nil {
		return nil, nil, err
	}
	ref := h.ConfigManager.SnmpSystem
	if ref == nil {
		ref = s.Vim.ServiceContent.SnmpSystem
	}
	if ref == nil || ref.Value == "" {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion, "host SNMP system is unavailable", "the host did not report configManager.snmpSystem", false, nil)
	}
	var snmpMO mo.HostSnmpSystem
	if err := s.PC.RetrieveOne(ctx, *ref, []string{"configuration"}, &snmpMO); err != nil {
		return nil, nil, errs.FromError(err)
	}
	spec := snmpMO.Configuration
	en := enabled
	spec.Enabled = &en
	if target != "" {
		spec.TrapTargets = []types.HostSnmpDestination{{HostName: target, Port: 162, Community: "public"}}
	}
	req := &types.ReconfigureSnmpAgent{This: *ref, Spec: spec}
	if _, err := methods.ReconfigureSnmpAgent(ctx, s.Vim, req); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return map[string]any{}, []string{}, nil
}

// HostPatchInstall не входит в MVP.
func HostPatchInstall(ctx context.Context, s *session.Session) (map[string]any, []string, error) {
	return nil, nil, errs.New(errs.CodeNotImplemented,
		"host patch installation is not part of the MVP",
		"use the Host Client or esxcli software vib on the host",
		false,
		nil)
}

// HostLogsTail проксирует чтение системного лога через SSH.
func HostLogsTail(ctx context.Context, s *session.Session, file string, lines int) (*ssh.LogsResult, []string, error) {
	return ssh.Logs(ctx, s, file, lines)
}
