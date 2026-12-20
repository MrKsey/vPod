package ops

import (
	"context"
	"fmt"
	"path"
	"sort"
	"strings"
	"time"

	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/vim25/mo"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// DeviceInfo — одно устройство ВМ.
type DeviceInfo struct {
	Key     int32  `json:"key"`
	Kind    string `json:"kind"`
	Label   string `json:"label"`
	Summary string `json:"summary"`
}

// ConfigInfo — данные vm.config.get.
type ConfigInfo struct {
	NumCPUs                int               `json:"numCpus"`
	MemoryMB               int64             `json:"memoryMB"`
	CpuHotAddEnabled       bool              `json:"cpuHotAddEnabled"`
	MemoryHotAddEnabled    bool              `json:"memoryHotAddEnabled"`
	GuestFullName          string            `json:"guestFullName"`
	PowerState             string            `json:"powerState"`
	ExtraConfig            map[string]string `json:"extraConfig"`
	Devices                []DeviceInfo      `json:"devices"`
	DatastoreName          string            `json:"datastoreName"`
	DatastoreFreeBytes     int64             `json:"datastoreFreeBytes"`
	DatastoreCapacityBytes int64             `json:"datastoreCapacityBytes"`
}

// ConfigSetRequest — аргументы vm.config.set.
type ConfigSetRequest struct {
	MorID             string
	NumCPUs           *int
	MemoryMB          *int64
	ExtraConfig       map[string]string
	ExtraConfigRemove []string
	Confirm           bool
}

// DiskAddRequest — аргументы vm.disk.add.
type DiskAddRequest struct {
	MorID      string
	CapacityGB int64
	Thin       bool
	Datastore  string
	Confirm    bool
}

func kindOfDevice(dev types.BaseVirtualDevice) string {
	if dev == nil {
		return ""
	}
	t := fmt.Sprintf("%T", dev)
	t = strings.TrimPrefix(t, "*")
	if i := strings.LastIndex(t, "."); i >= 0 {
		t = t[i+1:]
	}
	return t
}

func deviceDescription(dev types.BaseVirtualDevice) (label, summary string) {
	vd := dev.GetVirtualDevice()
	if vd == nil || vd.DeviceInfo == nil {
		return "", ""
	}
	desc := vd.DeviceInfo.GetDescription()
	if desc == nil {
		return "", ""
	}
	return desc.Label, desc.Summary
}

func boolPtrVal(p *bool) bool {
	if p == nil {
		return false
	}
	return *p
}

func requireVMConfig(vm *mo.VirtualMachine) error {
	if vm == nil || vm.Config == nil {
		return errs.New(errs.CodePropertyNotFound, "VM configuration is unavailable", "the host did not return VirtualMachine.Config", false, nil)
	}
	return nil
}

// parseDatastorePath разбирает "[datastore] vm/vm.vmx".
func parseDatastorePath(p string) (dsName, relPath string, ok bool) {
	s := strings.TrimSpace(p)
	if !strings.HasPrefix(s, "[") {
		return "", "", false
	}
	end := strings.Index(s, "]")
	if end <= 1 {
		return "", "", false
	}
	dsName = strings.TrimSpace(s[1:end])
	relPath = strings.TrimSpace(s[end+1:])
	relPath = strings.TrimLeft(relPath, "/")
	if dsName == "" {
		return "", "", false
	}
	return dsName, relPath, true
}

func findDatastoreObject(ctx context.Context, s *session.Session, name string) (*object.Datastore, error) {
	ds, err := s.Finder.Datastore(ctx, name)
	if err == nil {
		return ds, nil
	}
	// Запасной путь: точное совпадение по имени среди всех хранилищ.
	if objs, lerr := s.Finder.DatastoreList(ctx, "*"); lerr == nil {
		for _, o := range objs {
			var m mo.Datastore
			if rerr := s.PC.RetrieveOne(ctx, o.Reference(), []string{"name", "summary"}, &m); rerr != nil {
				continue
			}
			if m.Name == name || m.Summary.Name == name {
				return o, nil
			}
		}
	}
	return nil, err
}

func datastoreSpace(ctx context.Context, s *session.Session, name string) (freeBytes, capacityBytes int64, found bool, err error) {
	ds, ferr := findDatastoreObject(ctx, s, name)
	if ferr != nil {
		return 0, 0, false, nil
	}
	var m mo.Datastore
	if rerr := s.PC.RetrieveOne(ctx, ds.Reference(), []string{"summary"}, &m); rerr != nil {
		if errs.CodeOf(rerr) == errs.CodeCancelled || errs.CodeOf(rerr) == errs.CodeTimeout {
			return 0, 0, false, errs.FromError(rerr)
		}
		return 0, 0, false, nil
	}
	return m.Summary.FreeSpace, m.Summary.Capacity, true, nil
}

func optionValuePair(v types.BaseOptionValue) (string, any, bool) {
	if v == nil {
		return "", nil, false
	}
	if ov, ok := v.(*types.OptionValue); ok {
		if ov == nil {
			return "", nil, false
		}
		return ov.Key, ov.Value, true
	}
	if ov := v.GetOptionValue(); ov != nil {
		return ov.Key, ov.Value, true
	}
	return "", nil, false
}

func stringifyOptionValue(v any) string {
	switch x := v.(type) {
	case nil:
		return ""
	case string:
		return x
	case []byte:
		return string(x)
	default:
		return fmt.Sprint(x)
	}
}

// ConfigGet возвращает конфигурацию ВМ.
func ConfigGet(ctx context.Context, s *session.Session, morID string) (*ConfigInfo, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	vm, err := retrieveVM(ctx, s, id, []string{"config", "runtime"})
	if err != nil {
		return nil, nil, err
	}
	if err := requireVMConfig(vm); err != nil {
		return nil, nil, err
	}
	warnings := []string{}
	out := &ConfigInfo{
		GuestFullName: vm.Config.GuestFullName,
		PowerState:    string(vm.Runtime.PowerState),
		ExtraConfig:   map[string]string{},
		Devices:       []DeviceInfo{},
	}
	if vm.Config.Hardware.NumCPU > 0 {
		out.NumCPUs = int(vm.Config.Hardware.NumCPU)
	}
	out.MemoryMB = int64(vm.Config.Hardware.MemoryMB)
	out.CpuHotAddEnabled = boolPtrVal(vm.Config.CpuHotAddEnabled)
	out.MemoryHotAddEnabled = boolPtrVal(vm.Config.MemoryHotAddEnabled)

	for _, ov := range vm.Config.ExtraConfig {
		k, v, ok := optionValuePair(ov)
		if !ok || k == "" {
			continue
		}
		out.ExtraConfig[k] = stringifyOptionValue(v)
	}
	for _, dev := range vm.Config.Hardware.Device {
		vd := dev.GetVirtualDevice()
		if vd == nil {
			continue
		}
		label, summary := deviceDescription(dev)
		out.Devices = append(out.Devices, DeviceInfo{
			Key:     vd.Key,
			Kind:    kindOfDevice(dev),
			Label:   label,
			Summary: summary,
		})
	}
	if dsName, _, ok := parseDatastorePath(vm.Config.Files.VmPathName); ok {
		out.DatastoreName = dsName
		free, capBytes, found, serr := datastoreSpace(ctx, s, dsName)
		if serr != nil {
			return nil, nil, serr
		}
		if found {
			out.DatastoreFreeBytes = free
			out.DatastoreCapacityBytes = capBytes
		} else {
			warnings = append(warnings, "datastore "+dsName+" is not found on the host")
		}
	} else {
		warnings = append(warnings, "VM configuration file path is empty; datastore is unknown")
	}
	return out, warnings, nil
}

// ConfigSet изменяет CPU, память и extraConfig ВМ.
func ConfigSet(ctx context.Context, s *session.Session, req ConfigSetRequest) (*TaskResult, []string, error) {
	id, err := requireMorID(req.MorID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if err := requireConfirm(req.Confirm, "reconfigure the VM"); err != nil {
		return nil, nil, err
	}
	hasChanges := req.NumCPUs != nil || req.MemoryMB != nil || len(req.ExtraConfig) > 0 || len(req.ExtraConfigRemove) > 0
	if !hasChanges {
		return nil, nil, errs.New(errs.CodeInternal, "no configuration changes requested", "set numCpus, memoryMB, extraConfig or extraConfigRemove", false, nil)
	}
	if req.NumCPUs != nil {
		if *req.NumCPUs < 1 || *req.NumCPUs > 1024 {
			return nil, nil, errs.New(errs.CodeInternal, "numCpus is out of range", "allowed: 1..1024", false, nil)
		}
	}
	if req.MemoryMB != nil {
		if *req.MemoryMB < 4 || *req.MemoryMB > 4194304 {
			return nil, nil, errs.New(errs.CodeInternal, "memoryMB is out of range", "allowed: 4..4194304 (multiple of 4)", false, nil)
		}
		if *req.MemoryMB%4 != 0 {
			return nil, nil, errs.New(errs.CodeInternal, "memoryMB must be a multiple of 4", "allowed: 4..4194304 (multiple of 4)", false, nil)
		}
	}
	removeSet := map[string]bool{}
	for _, k := range req.ExtraConfigRemove {
		if err := validateExtraKey(k); err != nil {
			return nil, nil, err
		}
		removeSet[k] = true
	}
	for k, v := range req.ExtraConfig {
		if err := validateExtraKey(k); err != nil {
			return nil, nil, err
		}
		if err := validateExtraValue(v); err != nil {
			return nil, nil, err
		}
		if removeSet[k] {
			return nil, nil, errs.New(errs.CodeInternal, "extraConfig key is both set and removed: "+k, "remove the key from one of the lists", false, nil)
		}
	}

	vm, err := retrieveVM(ctx, s, id, []string{"config", "runtime"})
	if err != nil {
		return nil, nil, err
	}
	if err := requireVMConfig(vm); err != nil {
		return nil, nil, err
	}
	warnings := []string{}
	poweredOn := vm.Runtime.PowerState == types.VirtualMachinePowerStatePoweredOn
	if poweredOn {
		if req.NumCPUs != nil && int32(*req.NumCPUs) != vm.Config.Hardware.NumCPU && !boolPtrVal(vm.Config.CpuHotAddEnabled) {
			return nil, nil, errs.New(errs.CodeTaskFailed,
				"CPU hot-add is disabled: the VM must be powered off to change numCpus",
				"power off the VM or enable CPU/memory hot-add",
				false,
				map[string]any{"powerState": string(vm.Runtime.PowerState), "cpuHotAddEnabled": false})
		}
		if req.MemoryMB != nil && *req.MemoryMB != int64(vm.Config.Hardware.MemoryMB) && !boolPtrVal(vm.Config.MemoryHotAddEnabled) {
			return nil, nil, errs.New(errs.CodeTaskFailed,
				"memory hot-add is disabled: the VM must be powered off to change memoryMB",
				"power off the VM or enable CPU/memory hot-add",
				false,
				map[string]any{"powerState": string(vm.Runtime.PowerState), "memoryHotAddEnabled": false})
		}
	}
	if req.MemoryMB != nil && *req.MemoryMB > int64(vm.Config.Hardware.MemoryMB) {
		deltaMB := *req.MemoryMB - int64(vm.Config.Hardware.MemoryMB)
		neededBytes := deltaMB * 1024 * 1024
		if dsName, _, ok := parseDatastorePath(vm.Config.Files.VmPathName); ok {
			free, _, found, serr := datastoreSpace(ctx, s, dsName)
			if serr != nil {
				return nil, nil, serr
			}
			if found {
				if free < neededBytes {
					return nil, nil, errs.New(errs.CodeTaskFailed,
						fmt.Sprintf("not enough free space on datastore %s", dsName),
						"free space on the datastore or reduce memoryMB",
						false,
						map[string]any{"datastore": dsName, "freeBytes": free, "neededBytes": neededBytes})
				}
			} else {
				warnings = append(warnings, "datastore "+dsName+" is not found; free space check is skipped")
			}
		}
	}

	spec := types.VirtualMachineConfigSpec{}
	if req.NumCPUs != nil {
		spec.NumCPUs = int32(*req.NumCPUs)
	}
	if req.MemoryMB != nil {
		spec.MemoryMB = *req.MemoryMB
	}
	keys := make([]string, 0, len(req.ExtraConfig))
	for k := range req.ExtraConfig {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		spec.ExtraConfig = append(spec.ExtraConfig, &types.OptionValue{Key: k, Value: req.ExtraConfig[k]})
	}
	remKeys := append([]string{}, req.ExtraConfigRemove...)
	sort.Strings(remKeys)
	for _, k := range remKeys {
		spec.ExtraConfig = append(spec.ExtraConfig, &types.OptionValue{Key: k, Value: ""})
	}

	vmObj := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vmObj.Reconfigure(ctx, spec)
	if err != nil {
		return nil, warnings, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, warnings, werr
	}
	return res, warnings, nil
}

// findControllerAndUnit ищет контроллер дисков и свободный unitNumber.
func findControllerAndUnit(devices []types.BaseVirtualDevice) (controller types.BaseVirtualDevice, controllerKey int32, unit int32, err error) {
	var scsi, ide []types.BaseVirtualDevice
	for _, dev := range devices {
		switch dev.(type) {
		case *types.VirtualLsiLogicController, *types.VirtualLsiLogicSASController,
			*types.VirtualBusLogicController, *types.ParaVirtualSCSIController, *types.VirtualSCSIController:
			scsi = append(scsi, dev)
		case *types.VirtualIDEController:
			ide = append(ide, dev)
		}
	}
	usedUnits := func(key int32) map[int32]bool {
		used := map[int32]bool{}
		for _, dev := range devices {
			vd := dev.GetVirtualDevice()
			if vd == nil || vd.ControllerKey != key || vd.UnitNumber == nil {
				continue
			}
			used[*vd.UnitNumber] = true
		}
		return used
	}
	for _, c := range scsi {
		key := c.GetVirtualDevice().Key
		used := usedUnits(key)
		for u := int32(0); u <= 15; u++ {
			if u == 7 {
				continue
			}
			if !used[u] {
				return c, key, u, nil
			}
		}
	}
	for _, c := range ide {
		key := c.GetVirtualDevice().Key
		used := usedUnits(key)
		for u := int32(0); u <= 1; u++ {
			if !used[u] {
				return c, key, u, nil
			}
		}
	}
	if len(scsi) > 0 || len(ide) > 0 {
		return nil, 0, 0, errs.New(errs.CodeTaskFailed, "no free unit number on the disk controller", "remove an unused disk or add another controller", false, nil)
	}
	return nil, 0, 0, errs.New(errs.CodeTaskFailed, "no SCSI or IDE controller found on the VM", "add a SCSI or IDE controller to the VM first", false, nil)
}

func existingDiskFiles(devices []types.BaseVirtualDevice) map[string]bool {
	out := map[string]bool{}
	for _, dev := range devices {
		disk, ok := dev.(*types.VirtualDisk)
		if !ok || disk.Backing == nil {
			continue
		}
		switch b := disk.Backing.(type) {
		case *types.VirtualDiskFlatVer2BackingInfo:
			if b.FileName != "" {
				out[b.FileName] = true
			}
		case *types.VirtualDiskSeSparseBackingInfo:
			if b.FileName != "" {
				out[b.FileName] = true
			}
		case *types.VirtualDiskSparseVer2BackingInfo:
			if b.FileName != "" {
				out[b.FileName] = true
			}
		case *types.VirtualDiskRawDiskMappingVer1BackingInfo:
			if b.FileName != "" {
				out[b.FileName] = true
			}
		}
	}
	return out
}

// DiskAdd добавляет новый виртуальный диск.
func DiskAdd(ctx context.Context, s *session.Session, req DiskAddRequest) (*TaskResult, []string, error) {
	id, err := requireMorID(req.MorID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if req.CapacityGB < 1 || req.CapacityGB > 60000 {
		return nil, nil, errs.New(errs.CodeInternal, "capacityGB is out of range", "allowed: 1..60000", false, nil)
	}
	if err := requireConfirm(req.Confirm, "add a disk to the VM"); err != nil {
		return nil, nil, err
	}
	vm, err := retrieveVM(ctx, s, id, []string{"config", "runtime", "name"})
	if err != nil {
		return nil, nil, err
	}
	if err := requireVMConfig(vm); err != nil {
		return nil, nil, err
	}
	controller, controllerKey, unit, err := findControllerAndUnit(vm.Config.Hardware.Device)
	if err != nil {
		return nil, nil, err
	}
	_ = controller

	vmDsName, vmRelPath, hasVMPath := parseDatastorePath(vm.Config.Files.VmPathName)
	dsName := strings.TrimSpace(req.Datastore)
	if dsName == "" {
		dsName = vmDsName
	}
	if dsName == "" {
		return nil, nil, errs.New(errs.CodeTaskFailed, "datastore is not specified and VM configuration path is unknown", "specify the datastore parameter", false, nil)
	}
	free, _, found, serr := datastoreSpace(ctx, s, dsName)
	if serr != nil {
		return nil, nil, serr
	}
	if !found {
		return nil, nil, errs.New(errs.CodeTaskFailed, "datastore is not found: "+dsName, "check the datastore name", false, map[string]any{"datastore": dsName})
	}
	neededBytes := req.CapacityGB * 1024 * 1024 * 1024
	if free < neededBytes {
		return nil, nil, errs.New(errs.CodeTaskFailed,
			fmt.Sprintf("not enough free space on datastore %s", dsName),
			"choose a smaller disk, enable thin provisioning or free space on the datastore",
			false,
			map[string]any{"datastore": dsName, "freeBytes": free, "neededBytes": neededBytes})
	}

	dir := ""
	base := ""
	if hasVMPath && vmRelPath != "" {
		dir = path.Dir(vmRelPath)
		if dir == "." || dir == "/" {
			dir = ""
		}
		base = strings.TrimSuffix(path.Base(vmRelPath), path.Ext(vmRelPath))
	}
	if base == "" {
		base = strings.TrimSpace(vm.Name)
		base = strings.NewReplacer(" ", "_", "/", "_", "\\", "_", "[", "_", "]", "_").Replace(base)
		if base == "" {
			base = "disk"
		}
	}
	existing := existingDiskFiles(vm.Config.Hardware.Device)
	makeName := func(suffix string) string {
		name := base + suffix + ".vmdk"
		if dir != "" {
			return fmt.Sprintf("[%s] %s/%s", dsName, dir, name)
		}
		return fmt.Sprintf("[%s] %s", dsName, name)
	}
	fileName := makeName("")
	if existing[fileName] {
		foundName := false
		for i := 1; i <= 1000; i++ {
			cand := makeName(fmt.Sprintf("_%d", i))
			if !existing[cand] {
				fileName = cand
				foundName = true
				break
			}
		}
		if !foundName {
			return nil, nil, errs.New(errs.CodeTaskFailed, "could not pick a unique disk file name", "remove old unused disk files or rename the VM directory", false, nil)
		}
	}

	thin := req.Thin
	unitVal := unit
	disk := &types.VirtualDisk{
		VirtualDevice: types.VirtualDevice{
			Key: -101,
			Backing: &types.VirtualDiskFlatVer2BackingInfo{
				VirtualDeviceFileBackingInfo: types.VirtualDeviceFileBackingInfo{
					FileName: fileName,
				},
				DiskMode:        "persistent",
				ThinProvisioned: &thin,
			},
			ControllerKey: controllerKey,
			UnitNumber:    &unitVal,
		},
		CapacityInKB: req.CapacityGB * 1024 * 1024,
	}
	spec := types.VirtualMachineConfigSpec{
		DeviceChange: []types.BaseVirtualDeviceConfigSpec{
			&types.VirtualDeviceConfigSpec{
				Operation:     types.VirtualDeviceConfigSpecOperationAdd,
				FileOperation: types.VirtualDeviceConfigSpecFileOperationCreate,
				Device:        disk,
			},
		},
	}
	vmObj := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vmObj.Reconfigure(ctx, spec)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return res, []string{}, nil
}

// DeviceRemove удаляет устройство ВМ по key.
func DeviceRemove(ctx context.Context, s *session.Session, morID string, deviceKey int32, confirm bool) (*TaskResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if err := requireConfirm(confirm, "remove the device"); err != nil {
		return nil, nil, err
	}
	vm, err := retrieveVM(ctx, s, id, []string{"config", "runtime"})
	if err != nil {
		return nil, nil, err
	}
	if err := requireVMConfig(vm); err != nil {
		return nil, nil, err
	}
	var target types.BaseVirtualDevice
	firstDiskKey := int32(0)
	hasFirstDisk := false
	for _, dev := range vm.Config.Hardware.Device {
		vd := dev.GetVirtualDevice()
		if vd == nil {
			continue
		}
		kind := kindOfDevice(dev)
		if kind == "VirtualDisk" && !hasFirstDisk {
			firstDiskKey = vd.Key
			hasFirstDisk = true
		}
		if vd.Key == deviceKey {
			target = dev
		}
	}
	if target == nil {
		return nil, nil, errs.New(errs.CodeTaskFailed, fmt.Sprintf("device %d is not found on the VM", deviceKey), "refresh the VM configuration and choose an existing device", false, map[string]any{"deviceKey": deviceKey})
	}
	kind := kindOfDevice(target)
	if strings.HasSuffix(kind, "Controller") {
		return nil, nil, errs.New(errs.CodeTaskFailed, "cannot remove a controller device: "+kind, "remove the attached devices first; SCSI/IDE controllers are protected", false, map[string]any{"deviceKey": deviceKey, "kind": kind})
	}
	if kind == "VirtualDisk" && hasFirstDisk && deviceKey == firstDiskKey {
		return nil, nil, errs.New(errs.CodeTaskFailed, "cannot remove the primary disk", "the boot disk is protected; additional disks can be removed", false, map[string]any{"deviceKey": deviceKey, "kind": kind})
	}
	spec := types.VirtualMachineConfigSpec{
		DeviceChange: []types.BaseVirtualDeviceConfigSpec{
			&types.VirtualDeviceConfigSpec{
				Operation: types.VirtualDeviceConfigSpecOperationRemove,
				Device:    target,
			},
		},
	}
	vmObj := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vmObj.Reconfigure(ctx, spec)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return res, []string{}, nil
}
