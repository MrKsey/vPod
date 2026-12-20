package ops

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/vim25/mo"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

func vmRef(morID string) types.ManagedObjectReference {
	return types.ManagedObjectReference{Type: "VirtualMachine", Value: morID}
}

func snapshotRef(snapshotID string) types.ManagedObjectReference {
	return types.ManagedObjectReference{Type: "VirtualMachineSnapshot", Value: snapshotID}
}

func retrieveVM(ctx context.Context, s *session.Session, morID string, paths []string) (*mo.VirtualMachine, error) {
	ref := vmRef(morID)
	var vm mo.VirtualMachine
	if err := s.PC.RetrieveOne(ctx, ref, paths, &vm); err != nil {
		return nil, errs.FromError(err)
	}
	return &vm, nil
}

// PowerOn запускает ВМ.
func PowerOn(ctx context.Context, s *session.Session, morID string) (*TaskResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	vm := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vm.PowerOn(ctx)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return res, []string{}, nil
}

// PowerOff выключает ВМ (требует подтверждения).
func PowerOff(ctx context.Context, s *session.Session, morID string, confirm bool) (*TaskResult, []string, error) {
	if err := requireConfirm(confirm, "power off the VM"); err != nil {
		return nil, nil, err
	}
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	vm := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vm.PowerOff(ctx)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return res, []string{}, nil
}

// Suspend приостанавливает ВМ.
func Suspend(ctx context.Context, s *session.Session, morID string) (*TaskResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	vm := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vm.Suspend(ctx)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return res, []string{}, nil
}

// Reset перезагружает ВМ жёстким сбросом (требует подтверждения).
func Reset(ctx context.Context, s *session.Session, morID string, confirm bool) (*TaskResult, []string, error) {
	if err := requireConfirm(confirm, "reset the VM"); err != nil {
		return nil, nil, err
	}
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	vm := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vm.Reset(ctx)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return res, []string{}, nil
}

// checkGuestOperation проверяет powerState и toolsStatus перед мягкими
// операциями через VMware Tools.
func checkGuestOperation(ctx context.Context, s *session.Session, morID string) error {
	vm, err := retrieveVM(ctx, s, morID, []string{"guest", "runtime", "summary.guest"})
	if err != nil {
		return err
	}
	powerState := string(vm.Runtime.PowerState)
	if powerState != string(types.VirtualMachinePowerStatePoweredOn) {
		return errs.New(errs.CodeTaskFailed,
			fmt.Sprintf("VM is not powered on (powerState=%s)", powerState),
			"power on the VM before using guest operations, or use a hard power operation",
			false,
			map[string]any{"powerState": powerState})
	}
	tools := ""
	if vm.Guest != nil && vm.Guest.ToolsStatus != "" {
		tools = string(vm.Guest.ToolsStatus)
	} else if vm.Summary.Guest != nil {
		tools = string(vm.Summary.Guest.ToolsStatus)
	}
	if tools != string(types.VirtualMachineToolsStatusToolsOk) && tools != string(types.VirtualMachineToolsStatusToolsOld) {
		return errs.New(errs.CodeTaskFailed,
			fmt.Sprintf("VMware Tools are not available (toolsStatus=%s)", tools),
			"install and start VMware Tools in the guest, or use powerOff/reset instead",
			false,
			map[string]any{"toolsStatus": tools})
	}
	return nil
}

// ShutdownGuest мягко выключает ВМ через VMware Tools.
func ShutdownGuest(ctx context.Context, s *session.Session, morID string, confirm bool) (*TaskResult, []string, error) {
	if err := requireConfirm(confirm, "shut down the guest"); err != nil {
		return nil, nil, err
	}
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if err := checkGuestOperation(ctx, s, id); err != nil {
		return nil, nil, err
	}
	start := time.Now()
	vm := object.NewVirtualMachine(s.Vim, vmRef(id))
	if err := vm.ShutdownGuest(ctx); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return &TaskResult{TaskKey: "", State: "success", Progress: 100, ErrorMsg: "", DurationMs: time.Since(start).Milliseconds()}, []string{}, nil
}

// RebootGuest мягко перезагружает ВМ через VMware Tools.
func RebootGuest(ctx context.Context, s *session.Session, morID string, confirm bool) (*TaskResult, []string, error) {
	if err := requireConfirm(confirm, "reboot the guest"); err != nil {
		return nil, nil, err
	}
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if err := checkGuestOperation(ctx, s, id); err != nil {
		return nil, nil, err
	}
	start := time.Now()
	vm := object.NewVirtualMachine(s.Vim, vmRef(id))
	if err := vm.RebootGuest(ctx); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return &TaskResult{TaskKey: "", State: "success", Progress: 100, ErrorMsg: "", DurationMs: time.Since(start).Milliseconds()}, []string{}, nil
}

// TaskStatus возвращает состояние задачи по её MoRef.
func TaskStatus(ctx context.Context, s *session.Session, taskKey string) (*TaskResult, []string, error) {
	key := strings.TrimSpace(taskKey)
	if key == "" {
		return nil, nil, errs.New(errs.CodeInternal, "taskKey is empty", "specify the task MoRef like task-123", false, nil)
	}
	ref := types.ManagedObjectReference{Type: "Task", Value: key}
	var tmo mo.Task
	if err := s.PC.RetrieveOne(ctx, ref, []string{"info"}, &tmo); err != nil {
		return nil, nil, errs.FromError(err)
	}
	return taskInfoResult(key, &tmo.Info, 0), []string{}, nil
}
