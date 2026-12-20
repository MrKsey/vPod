// Package tasks reads the host task list (read-only).
package tasks

import (
	"context"
	"time"

	"github.com/vmware/govmomi/task"
	"github.com/vmware/govmomi/vim25/mo"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/compat"
	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// Task is one entry of tasks.recent.
type Task struct {
	Key         string `json:"key"`
	TsMs        int64  `json:"tsMs"`
	Description string `json:"description"`
	State       string `json:"state"`
	Progress    int32  `json:"progress"`
	ErrorMsg    string `json:"errorMsg"`
	EntityName  string `json:"entityName"`
}

// Result is the data of tasks.recent.
type Result struct {
	Tasks []Task `json:"tasks"`
}

const defaultLimit = 50

func toTask(ti types.TaskInfo) Task {
	out := Task{
		Key:         ti.Key,
		TsMs:        ti.StartTime.UnixMilli(),
		Description: ti.DescriptionId,
		State:       string(ti.State),
		Progress:    ti.Progress,
		EntityName:  ti.EntityName,
	}
	if ti.Error != nil {
		out.ErrorMsg = ti.Error.LocalizedMessage
	}
	if out.Description == "" {
		out.Description = ti.EntityName
	}
	return out
}

func isFatal(err error) bool {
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

// Recent returns tasks.recent. ESXi 6.7 implements TaskManager.recentTask but
// not CreateCollectorForTasks, so recentTask is the primary source and the
// history collector is only a fallback when recentTask is empty.
func Recent(ctx context.Context, s *session.Session, limit int) (*Result, []string, error) {
	out := &Result{Tasks: []Task{}}
	warnings := []string{}
	if limit <= 0 {
		limit = defaultLimit
	}
	if limit > 200 {
		limit = 200
	}
	if s.Vim.ServiceContent.TaskManager == nil {
		return out, []string{"TaskManager is unavailable on the host"}, nil
	}
	tmRef := *s.Vim.ServiceContent.TaskManager
	var tm mo.TaskManager
	var refs []types.ManagedObjectReference
	if err := s.PC.RetrieveOne(ctx, tmRef, []string{"recentTask"}, &tm); err != nil {
		if isFatal(err) {
			return nil, warnings, errs.FromError(err)
		}
		warnings = append(warnings, "TaskManager.recentTask is unavailable: "+shortErr(err))
	} else {
		refs = tm.RecentTask
	}
	if len(refs) > limit {
		refs = refs[:limit]
	}
	for _, ref := range refs {
		var tmo mo.Task
		if err := s.PC.RetrieveOne(ctx, ref, []string{"info"}, &tmo); err != nil {
			if isFatal(err) {
				return nil, warnings, errs.FromError(err)
			}
			warnings = append(warnings, "task "+ref.Value+": "+shortErr(err))
			continue
		}
		out.Tasks = append(out.Tasks, toTask(tmo.Info))
	}
	if len(refs) == 0 {
		// CreateCollectorForTasks появился в API 6.5: на 5.x/6.0 не вызываем.
		if !compat.Supported(s.ApiVersion, "TaskManager.CreateCollectorForTasks") {
			warnings = append(warnings, "task history collector requires API 6.5+ (host API "+s.ApiVersion+")")
			if len(out.Tasks) == 0 {
				warnings = append(warnings, "no tasks found")
			}
			return out, warnings, nil
		}
		end := time.Now()
		begin := end.Add(-24 * time.Hour)
		tmMgr := task.NewManager(s.Vim)
		col, cerr := tmMgr.CreateCollectorForTasks(ctx, types.TaskFilterSpec{
			Time: &types.TaskFilterSpecByTime{
				TimeType:  types.TaskFilterSpecTimeOptionStartedTime,
				BeginTime: &begin,
				EndTime:   &end,
			},
		})
		if cerr != nil {
			if isFatal(cerr) {
				return nil, warnings, errs.FromError(cerr)
			}
			warnings = append(warnings, "no recent tasks: "+shortErr(cerr))
		} else {
			infos, rerr := col.ReadNextTasks(ctx, int32(limit))
			_ = col.Destroy(ctx)
			if rerr != nil {
				if isFatal(rerr) {
					return nil, warnings, errs.FromError(rerr)
				}
				warnings = append(warnings, "ReadNextTasks: "+shortErr(rerr))
			} else {
				for _, ti := range infos {
					out.Tasks = append(out.Tasks, toTask(ti))
				}
			}
		}
	}
	if len(out.Tasks) == 0 {
		warnings = append(warnings, "no tasks found")
	}
	return out, warnings, nil
}
