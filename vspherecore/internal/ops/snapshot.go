package ops

import (
	"context"
	"strings"
	"time"

	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/vim25/methods"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// SnapshotNode — узел дерева снапшотов.
type SnapshotNode struct {
	ID           string         `json:"id"`
	Name         string         `json:"name"`
	Description  string         `json:"description"`
	CreateTimeMs int64          `json:"createTimeMs"`
	State        string         `json:"state"`
	Quiesced     bool           `json:"quiesced"`
	Children     []SnapshotNode `json:"children"`
}

// SnapshotListResult — данные snapshot.list.
type SnapshotListResult struct {
	Snapshots []SnapshotNode `json:"snapshots"`
	CurrentID string         `json:"currentId"`
}

func buildSnapshotNodes(list []types.VirtualMachineSnapshotTree) []SnapshotNode {
	out := make([]SnapshotNode, 0, len(list))
	for _, st := range list {
		node := SnapshotNode{
			ID:           st.Snapshot.Value,
			Name:         st.Name,
			Description:  st.Description,
			CreateTimeMs: st.CreateTime.UnixMilli(),
			State:        string(st.State),
			Quiesced:     st.Quiesced,
			Children:     []SnapshotNode{},
		}
		if len(st.ChildSnapshotList) > 0 {
			node.Children = buildSnapshotNodes(st.ChildSnapshotList)
		}
		out = append(out, node)
	}
	return out
}

// SnapshotList возвращает дерево снапшотов ВМ.
func SnapshotList(ctx context.Context, s *session.Session, morID string) (*SnapshotListResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	vm, err := retrieveVM(ctx, s, id, []string{"snapshot"})
	if err != nil {
		return nil, nil, err
	}
	res := &SnapshotListResult{Snapshots: []SnapshotNode{}, CurrentID: ""}
	if vm.Snapshot == nil {
		return res, []string{"no snapshots"}, nil
	}
	res.Snapshots = buildSnapshotNodes(vm.Snapshot.RootSnapshotList)
	if vm.Snapshot.CurrentSnapshot != nil {
		res.CurrentID = vm.Snapshot.CurrentSnapshot.Value
	}
	if len(res.Snapshots) == 0 {
		return res, []string{"no snapshots"}, nil
	}
	return res, []string{}, nil
}

// SnapshotCreate создаёт снапшот ВМ.
func SnapshotCreate(ctx context.Context, s *session.Session, morID, name, description string, memory, quiesce, confirm bool) (*TaskResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	snapName, err := validateSnapshotName(name)
	if err != nil {
		return nil, nil, err
	}
	if err := requireConfirm(confirm, "create a snapshot"); err != nil {
		return nil, nil, err
	}
	vm := object.NewVirtualMachine(s.Vim, vmRef(id))
	start := time.Now()
	t, err := vm.CreateSnapshot(ctx, snapName, description, memory, quiesce)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	res, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return res, []string{}, nil
}

// SnapshotRevert откатывает ВМ к снапшоту (или к текущему, если id пуст).
func SnapshotRevert(ctx context.Context, s *session.Session, morID, snapshotID string, confirm bool) (*TaskResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if err := requireConfirm(confirm, "revert to the snapshot"); err != nil {
		return nil, nil, err
	}
	start := time.Now()
	snapID := strings.TrimSpace(snapshotID)
	var t *object.Task
	if snapID == "" {
		vm := object.NewVirtualMachine(s.Vim, vmRef(id))
		t, err = vm.RevertToCurrentSnapshot(ctx, false)
	} else {
		req := &types.RevertToSnapshot_Task{This: snapshotRef(snapID)}
		res, rerr := methods.RevertToSnapshot_Task(ctx, s.Vim, req)
		if rerr != nil {
			return nil, nil, errs.FromError(rerr)
		}
		t = object.NewTask(s.Vim, res.Returnval)
	}
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	result, werr := waitTask(ctx, t, start)
	if werr != nil {
		return nil, nil, werr
	}
	return result, []string{}, nil
}

// SnapshotRemove удаляет снапшот.
func SnapshotRemove(ctx context.Context, s *session.Session, morID, snapshotID string, removeChildren, confirm bool) (*TaskResult, []string, error) {
	if _, err := requireMorID(morID, "VM"); err != nil {
		return nil, nil, err
	}
	snapID := strings.TrimSpace(snapshotID)
	if snapID == "" {
		return nil, nil, errs.New(errs.CodeInternal, "snapshotId is empty", "specify the snapshot MoRef like snapshot-123", false, nil)
	}
	if err := requireConfirm(confirm, "remove the snapshot"); err != nil {
		return nil, nil, err
	}
	start := time.Now()
	req := &types.RemoveSnapshot_Task{
		This:           snapshotRef(snapID),
		RemoveChildren: removeChildren,
	}
	res, err := methods.RemoveSnapshot_Task(ctx, s.Vim, req)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	result, werr := waitTask(ctx, object.NewTask(s.Vim, res.Returnval), start)
	if werr != nil {
		return nil, nil, werr
	}
	return result, []string{}, nil
}

// SnapshotRemoveAll удаляет все снапшоты ВМ.
func SnapshotRemoveAll(ctx context.Context, s *session.Session, morID string, confirm bool) (*TaskResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if err := requireConfirm(confirm, "remove all snapshots"); err != nil {
		return nil, nil, err
	}
	start := time.Now()
	req := &types.RemoveAllSnapshots_Task{This: vmRef(id)}
	res, err := methods.RemoveAllSnapshots_Task(ctx, s.Vim, req)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	result, werr := waitTask(ctx, object.NewTask(s.Vim, res.Returnval), start)
	if werr != nil {
		return nil, nil, werr
	}
	return result, []string{}, nil
}
