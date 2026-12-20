// Package inventory reads host facts: about, summary, VMs, datastores,
// network, license and capabilities. All operations are read-only.
package inventory

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/vmware/govmomi/vim25/mo"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// About is the data of host.about.
type About struct {
	Name          string `json:"name"`
	Version       string `json:"version"`
	Build         string `json:"build"`
	ApiVersion    string `json:"apiVersion"`
	ProductLineId string `json:"productLineId"`
	OsType        string `json:"osType"`
	// MorId — MoRef хоста (например "ha-host"); нужен для таблицы entity.
	MorId string `json:"morId"`
}

// Hardware is the hardware part of host.summary.
type Hardware struct {
	Vendor          string   `json:"vendor"`
	Model           string   `json:"model"`
	Uuid            string   `json:"uuid"`
	CpuModel        string   `json:"cpuModel"`
	CpuMhz          *float64 `json:"cpuMhz"`
	NumCpuPkgs      int      `json:"numCpuPkgs"`
	NumCpuCores     int      `json:"numCpuCores"`
	NumCpuThreads   int      `json:"numCpuThreads"`
	NumNics         int      `json:"numNics"`
	NumHBAs         int      `json:"numHbas"`
	MemorySizeBytes *int64   `json:"memorySizeBytes"`
}

// QuickStats is the quickStats part of host.summary.
type QuickStats struct {
	OverallCpuUsageMhz   *float64 `json:"overallCpuUsageMhz"`
	OverallMemoryUsageMb *float64 `json:"overallMemoryUsageMb"`
	UptimeSec            *int64   `json:"uptimeSec"`
}

// Runtime is the runtime part of host.summary.
type Runtime struct {
	ConnectionState   string `json:"connectionState"`
	PowerState        string `json:"powerState"`
	InMaintenanceMode bool   `json:"inMaintenanceMode"`
	BootTimeMs        *int64 `json:"bootTimeMs"`
}

// HostSummary is the data of host.summary.
type HostSummary struct {
	Hardware   Hardware   `json:"hardware"`
	QuickStats QuickStats `json:"quickStats"`
	Runtime    Runtime    `json:"runtime"`
	UptimeSec  *int64     `json:"uptimeSec"`
}

// VMConfig is the optional config part of a VM entry.
type VMConfig struct {
	GuestFullName string `json:"guestFullName"`
	NumCpu        int    `json:"numCpu"`
	MemoryMB      int64  `json:"memoryMB"`
	Version       string `json:"version"`
	Uuid          string `json:"uuid"`
	Firmware      string `json:"firmware"`
}

// VM is one entry of inventory.vms.
type VM struct {
	MorId           string    `json:"morId"`
	Name            string    `json:"name"`
	PowerState      string    `json:"powerState"`
	ConnectionState string    `json:"connectionState"`
	NumCpu          *int      `json:"numCpu"`
	MemoryMB        *int64    `json:"memoryMB"`
	GuestFullName   string    `json:"guestFullName"`
	ToolsStatus     string    `json:"toolsStatus"`
	GuestIp         *string   `json:"guestIp"`
	HostMor         *string   `json:"hostMor"`
	SnapshotCount   *int      `json:"snapshotCount"`
	CpuUsageMhz     *float64  `json:"cpuUsageMhz"`
	MemoryUsageMb   *float64  `json:"memoryUsageMb"`
	Config          *VMConfig `json:"config,omitempty"`
}

// Datastore is one entry of inventory.datastores.
type Datastore struct {
	MorId         string `json:"morId"`
	Name          string `json:"name"`
	Type          string `json:"type"`
	CapacityBytes int64  `json:"capacityBytes"`
	FreeBytes     int64  `json:"freeBytes"`
	Accessible    bool   `json:"accessible"`
	Url           string `json:"url"`
}

// Pnic is one physical NIC.
type Pnic struct {
	Device             string `json:"device"`
	Mac                string `json:"mac"`
	Driver             string `json:"driver"`
	Pci                string `json:"pci"`
	LinkSpeedMb        *int   `json:"linkSpeedMb"`
	Duplex             string `json:"duplex"`
	WakeOnLanSupported bool   `json:"wakeOnLanSupported"`
}

// Vnic is one VMkernel NIC.
type Vnic struct {
	Device     string   `json:"device"`
	Portgroup  string   `json:"portgroup"`
	Mac        string   `json:"mac"`
	Mtu        int      `json:"mtu"`
	Dhcp       bool     `json:"dhcp"`
	IpAddress  []string `json:"ipAddress"`
	SubnetMask []string `json:"subnetMask"`
}

// Vswitch is one virtual switch.
type Vswitch struct {
	Name              string   `json:"name"`
	NumPorts          int      `json:"numPorts"`
	NumPortsAvailable int      `json:"numPortsAvailable"`
	Mtu               int      `json:"mtu"`
	Uplinks           []string `json:"uplinks"`
	Portgroups        []string `json:"portgroups"`
}

// Network is the data of inventory.network.
type Network struct {
	Pnic    []Pnic    `json:"pnic"`
	Vnic    []Vnic    `json:"vnic"`
	Vswitch []Vswitch `json:"vswitch"`
}

func ptrFloat(v float64) *float64 { return &v }
func ptrInt(v int) *int           { return &v }
func ptrInt64(v int64) *int64     { return &v }
func ptrStr(v string) *string     { return &v }

// fatalErr reports whether an error must abort the operation instead of
// becoming a warning.
func fatalErr(err error) bool {
	switch errs.CodeOf(err) {
	case errs.CodeCancelled, errs.CodeTimeout, errs.CodeSessionExpired,
		errs.CodeAuthFailed, errs.CodeAuthLocked, errs.CodeNetworkUnreachable,
		errs.CodeTLSHandshake, errs.CodeTLSUntrusted, errs.CodeTLSPinMismatch:
		return true
	}
	return false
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

func isNotFound(err error) bool {
	if err == nil {
		return false
	}
	if errs.CodeOf(err) == errs.CodePropertyNotFound {
		return true
	}
	low := strings.ToLower(err.Error())
	return strings.Contains(low, "not found") || strings.Contains(low, "notfound")
}

// retrieveHostProps reads the given host properties in one call and falls
// back to one property at a time when the combined call fails.
func retrieveHostProps(ctx context.Context, s *session.Session, ref types.ManagedObjectReference, paths []string, dst *mo.HostSystem) (warnings []string, failed map[string]bool, err error) {
	warnings = []string{}
	failed = map[string]bool{}
	if e := s.PC.RetrieveOne(ctx, ref, paths, dst); e == nil {
		return warnings, failed, nil
	} else if fatalErr(e) {
		return nil, nil, errs.FromError(e)
	}
	for _, p := range paths {
		if e := s.PC.RetrieveOne(ctx, ref, []string{p}, dst); e != nil {
			if fatalErr(e) {
				return nil, nil, errs.FromError(e)
			}
			failed[p] = true
			warnings = append(warnings, fmt.Sprintf("property %s is unavailable: %s", p, shortErr(e)))
		}
	}
	return warnings, failed, nil
}

// AboutInfo returns the host product information from ServiceContent.About.
func AboutInfo(ctx context.Context, s *session.Session) (*About, []string, error) {
	about := s.Vim.ServiceContent.About
	out := &About{
		Name:          about.Name,
		Version:       about.Version,
		Build:         about.Build,
		ApiVersion:    about.ApiVersion,
		ProductLineId: about.ProductLineId,
		OsType:        about.OsType,
	}
	warnings := []string{}
	if out.Name == "" || out.Version == "" {
		warnings = append(warnings, "ServiceContent.About is incomplete")
	}
	if ref, err := s.HostRefOrErr(); err == nil {
		out.MorId = ref.Value
	} else {
		warnings = append(warnings, "host MoRef is unavailable: "+err.Error())
	}
	return out, warnings, nil
}

// Summary returns host.summary.
func Summary(ctx context.Context, s *session.Session) (*HostSummary, []string, error) {
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, nil, err
	}
	var hs mo.HostSystem
	warnings, failed, err := retrieveHostProps(ctx, s, ref, []string{"summary.hardware", "summary.quickStats", "runtime"}, &hs)
	if err != nil {
		return nil, nil, err
	}
	out := &HostSummary{
		Hardware:   Hardware{},
		QuickStats: QuickStats{},
		Runtime:    Runtime{},
	}
	if hw := hs.Summary.Hardware; hw != nil {
		out.Hardware = Hardware{
			Vendor:          hw.Vendor,
			Model:           hw.Model,
			Uuid:            hw.Uuid,
			CpuModel:        hw.CpuModel,
			CpuMhz:          ptrFloat(float64(hw.CpuMhz)),
			NumCpuPkgs:      int(hw.NumCpuPkgs),
			NumCpuCores:     int(hw.NumCpuCores),
			NumCpuThreads:   int(hw.NumCpuThreads),
			NumNics:         int(hw.NumNics),
			NumHBAs:         int(hw.NumHBAs),
			MemorySizeBytes: ptrInt64(hw.MemorySize),
		}
	} else {
		warnings = append(warnings, "summary.hardware is missing")
	}
	if !failed["summary.quickStats"] {
		qs := hs.Summary.QuickStats
		out.QuickStats = QuickStats{
			OverallCpuUsageMhz:   ptrFloat(float64(qs.OverallCpuUsage)),
			OverallMemoryUsageMb: ptrFloat(float64(qs.OverallMemoryUsage)),
			UptimeSec:            ptrInt64(int64(qs.Uptime)),
		}
		out.UptimeSec = ptrInt64(int64(qs.Uptime))
	} else {
		warnings = append(warnings, "summary.quickStats is missing: values are null")
	}
	if !failed["runtime"] {
		rt := hs.Runtime
		out.Runtime = Runtime{
			ConnectionState:   string(rt.ConnectionState),
			PowerState:        string(rt.PowerState),
			InMaintenanceMode: rt.InMaintenanceMode,
			BootTimeMs:        timePtrMs(rt.BootTime),
		}
	} else {
		warnings = append(warnings, "runtime is missing: values are null")
	}
	return out, warnings, nil
}

func timePtrMs(t *time.Time) *int64 {
	if t == nil || t.IsZero() {
		return nil
	}
	v := t.UnixMilli()
	return &v
}

// VMs returns inventory.vms.
func VMs(ctx context.Context, s *session.Session, includeConfig bool) ([]VM, []string, error) {
	objs, err := s.Finder.VirtualMachineList(ctx, "*")
	if err != nil {
		if isNotFound(err) {
			return []VM{}, []string{"no virtual machines found"}, nil
		}
		return nil, nil, errs.FromError(err)
	}
	refs := make([]types.ManagedObjectReference, 0, len(objs))
	for _, o := range objs {
		refs = append(refs, o.Reference())
	}
	paths := []string{"name", "summary", "runtime", "guest", "snapshot"}
	if includeConfig {
		paths = append(paths, "config")
	}
	mos, warnings, err := retrieveVMs(ctx, s, refs, paths)
	if err != nil {
		return nil, nil, err
	}
	out := make([]VM, 0, len(mos))
	for _, vm := range mos {
		item := VM{
			MorId:           vm.Self.Value,
			Name:            vm.Name,
			PowerState:      string(vm.Runtime.PowerState),
			ConnectionState: string(vm.Runtime.ConnectionState),
		}
		if item.Name == "" {
			item.Name = item.MorId
		}
		cfg := vm.Summary.Config
		if cfg.NumCpu > 0 {
			item.NumCpu = ptrInt(int(cfg.NumCpu))
		}
		if cfg.MemorySizeMB > 0 {
			item.MemoryMB = ptrInt64(int64(cfg.MemorySizeMB))
		}
		item.GuestFullName = cfg.GuestFullName
		if vm.Guest != nil {
			item.ToolsStatus = string(vm.Guest.ToolsStatus)
			if vm.Guest.IpAddress != "" {
				item.GuestIp = ptrStr(vm.Guest.IpAddress)
			}
		}
		if item.ToolsStatus == "" && vm.Summary.Guest != nil {
			item.ToolsStatus = string(vm.Summary.Guest.ToolsStatus)
		}
		if item.GuestIp == nil && vm.Summary.Guest != nil && vm.Summary.Guest.IpAddress != "" {
			item.GuestIp = ptrStr(vm.Summary.Guest.IpAddress)
		}
		if vm.Runtime.Host != nil && vm.Runtime.Host.Value != "" {
			item.HostMor = ptrStr(vm.Runtime.Host.Value)
		}
		count := 0
		if vm.Snapshot != nil {
			count = countSnapshots(vm.Snapshot.RootSnapshotList)
		}
		item.SnapshotCount = ptrInt(count)
		qs := vm.Summary.QuickStats
		item.CpuUsageMhz = ptrFloat(float64(qs.OverallCpuUsage))
		item.MemoryUsageMb = ptrFloat(float64(qs.GuestMemoryUsage))
		if includeConfig && vm.Config != nil {
			vc := vm.Config
			item.Config = &VMConfig{
				GuestFullName: vc.GuestFullName,
				NumCpu:        int(vc.Hardware.NumCPU),
				MemoryMB:      int64(vc.Hardware.MemoryMB),
				Version:       vc.Version,
				Uuid:          vc.Uuid,
				Firmware:      vc.Firmware,
			}
		}
		out = append(out, item)
	}
	return out, warnings, nil
}

func retrieveVMs(ctx context.Context, s *session.Session, refs []types.ManagedObjectReference, paths []string) ([]mo.VirtualMachine, []string, error) {
	var mos []mo.VirtualMachine
	err := s.PC.Retrieve(ctx, refs, paths, &mos)
	if err == nil {
		return mos, []string{}, nil
	}
	if fatalErr(err) {
		return nil, nil, errs.FromError(err)
	}
	out := make([]mo.VirtualMachine, 0, len(refs))
	warnings := []string{fmt.Sprintf("batch VM read failed (%s); reading one by one", shortErr(err))}
	for _, ref := range refs {
		var vm mo.VirtualMachine
		if e := s.PC.RetrieveOne(ctx, ref, paths, &vm); e != nil {
			if fatalErr(e) {
				return nil, nil, errs.FromError(e)
			}
			warnings = append(warnings, fmt.Sprintf("VM %s: properties are unavailable: %s", ref.Value, shortErr(e)))
			var base mo.VirtualMachine
			if e2 := s.PC.RetrieveOne(ctx, ref, []string{"name"}, &base); e2 == nil {
				vm.Name = base.Name
			}
			vm.Self = ref
		}
		out = append(out, vm)
	}
	return out, warnings, nil
}

func countSnapshots(list []types.VirtualMachineSnapshotTree) int {
	n := 0
	for _, s := range list {
		n++
		if len(s.ChildSnapshotList) > 0 {
			n += countSnapshots(s.ChildSnapshotList)
		}
	}
	return n
}

// Datastores returns inventory.datastores.
func Datastores(ctx context.Context, s *session.Session) ([]Datastore, []string, error) {
	objs, err := s.Finder.DatastoreList(ctx, "*")
	if err != nil {
		if isNotFound(err) {
			return []Datastore{}, []string{"no datastores found"}, nil
		}
		return nil, nil, errs.FromError(err)
	}
	refs := make([]types.ManagedObjectReference, 0, len(objs))
	for _, o := range objs {
		refs = append(refs, o.Reference())
	}
	var mos []mo.Datastore
	warnings := []string{}
	if err := s.PC.Retrieve(ctx, refs, []string{"name", "summary"}, &mos); err != nil {
		if fatalErr(err) {
			return nil, nil, errs.FromError(err)
		}
		warnings = append(warnings, fmt.Sprintf("batch datastore read failed (%s); reading one by one", shortErr(err)))
		mos = make([]mo.Datastore, 0, len(refs))
		for _, ref := range refs {
			var ds mo.Datastore
			if e := s.PC.RetrieveOne(ctx, ref, []string{"name", "summary"}, &ds); e != nil {
				if fatalErr(e) {
					return nil, nil, errs.FromError(e)
				}
				warnings = append(warnings, fmt.Sprintf("datastore %s: properties are unavailable: %s", ref.Value, shortErr(e)))
				ds.Self = ref
			}
			mos = append(mos, ds)
		}
	}
	out := make([]Datastore, 0, len(mos))
	for _, ds := range mos {
		name := ds.Name
		if name == "" {
			name = ds.Summary.Name
		}
		out = append(out, Datastore{
			MorId:         ds.Self.Value,
			Name:          name,
			Type:          ds.Summary.Type,
			CapacityBytes: ds.Summary.Capacity,
			FreeBytes:     ds.Summary.FreeSpace,
			Accessible:    ds.Summary.Accessible,
			Url:           ds.Summary.Url,
		})
	}
	return out, warnings, nil
}

// NetworkInfo returns inventory.network.
func NetworkInfo(ctx context.Context, s *session.Session) (*Network, []string, error) {
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, nil, err
	}
	var hs mo.HostSystem
	warnings, _, err := retrieveHostProps(ctx, s, ref, []string{"config.network"}, &hs)
	if err != nil {
		return nil, nil, err
	}
	out := &Network{Pnic: []Pnic{}, Vnic: []Vnic{}, Vswitch: []Vswitch{}}
	if hs.Config == nil || hs.Config.Network == nil {
		warnings = append(warnings, "config.network is missing")
		return out, warnings, nil
	}
	net := hs.Config.Network
	for _, p := range net.Pnic {
		item := Pnic{
			Device:             p.Device,
			Mac:                p.Mac,
			Driver:             p.Driver,
			Pci:                p.Pci,
			WakeOnLanSupported: p.WakeOnLanSupported,
		}
		if p.LinkSpeed != nil {
			item.LinkSpeedMb = ptrInt(int(p.LinkSpeed.SpeedMb))
			if p.LinkSpeed.Duplex {
				item.Duplex = "full"
			} else {
				item.Duplex = "half"
			}
		}
		out.Pnic = append(out.Pnic, item)
	}
	for _, v := range net.Vnic {
		item := Vnic{
			Device:     v.Device,
			Portgroup:  v.Portgroup,
			Mac:        v.Spec.Mac,
			Mtu:        int(v.Spec.Mtu),
			IpAddress:  []string{},
			SubnetMask: []string{},
		}
		if v.Spec.Ip != nil {
			item.Dhcp = v.Spec.Ip.Dhcp
			if v.Spec.Ip.IpAddress != "" {
				item.IpAddress = append(item.IpAddress, v.Spec.Ip.IpAddress)
			}
			if v.Spec.Ip.SubnetMask != "" {
				item.SubnetMask = append(item.SubnetMask, v.Spec.Ip.SubnetMask)
			}
		}
		out.Vnic = append(out.Vnic, item)
	}
	for _, sw := range net.Vswitch {
		item := Vswitch{
			Name:              sw.Name,
			NumPorts:          int(sw.NumPorts),
			NumPortsAvailable: int(sw.NumPortsAvailable),
			Mtu:               int(sw.Mtu),
			Uplinks:           append([]string{}, sw.Pnic...),
			Portgroups:        append([]string{}, sw.Portgroup...),
		}
		out.Vswitch = append(out.Vswitch, item)
	}
	return out, warnings, nil
}
