package ops

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// TaskResult — результат асинхронной операции vSphere.
type TaskResult struct {
	TaskKey    string `json:"taskKey"`
	State      string `json:"state"` // success | error | running
	Progress   int    `json:"progress"`
	ErrorMsg   string `json:"errorMsg"`
	DurationMs int64  `json:"durationMs"`
}

// requireConfirm проверяет флаг подтверждения разрушающей операции.
func requireConfirm(confirm bool, what string) error {
	if !confirm {
		return errs.New(errs.CodeTaskFailed, "confirmation required", "set confirm=true to "+what, false, nil)
	}
	return nil
}

// taskInfoResult превращает TaskInfo в контрактный TaskResult.
func taskInfoResult(fallbackKey string, ti *types.TaskInfo, durationMs int64) *TaskResult {
	key := fallbackKey
	if ti.Key != "" {
		key = ti.Key
	}
	state := "running"
	switch ti.State {
	case types.TaskInfoStateSuccess:
		state = "success"
	case types.TaskInfoStateError:
		state = "error"
	case types.TaskInfoStateQueued, types.TaskInfoStateRunning:
		state = "running"
	}
	msg := ""
	if ti.Error != nil {
		msg = ti.Error.LocalizedMessage
		if msg == "" && ti.Error.Fault != nil {
			msg = fmt.Sprintf("%T", ti.Error.Fault)
		}
		msg = errs.SanitizeText(msg)
	}
	return &TaskResult{
		TaskKey:    key,
		State:      state,
		Progress:   int(ti.Progress),
		ErrorMsg:   msg,
		DurationMs: durationMs,
	}
}

// waitTask ждёт завершения задачи. При истечении/отмене ctx возвращает
// state "running" и taskKey, чтобы Android мог опросить vm.taskStatus.
// Ошибка самой задачи (TaskInfo.Error) не является ошибкой Go-вызова.
func waitTask(ctx context.Context, t *object.Task, start time.Time) (*TaskResult, error) {
	if t == nil {
		return nil, errs.New(errs.CodeInternal, "task is nil", "the host did not return a task reference", false, nil)
	}
	key := t.Reference().Value
	type waitOutcome struct {
		info *types.TaskInfo
		err  error
	}
	ch := make(chan waitOutcome, 1)
	go func() {
		// WaitForResultEx использует общий PropertyCollector; вызовы к одному
		// хосту сериализованы семафором сессии.
		ti, err := t.WaitForResultEx(ctx)
		ch <- waitOutcome{info: ti, err: err}
	}()
	select {
	case <-ctx.Done():
		return &TaskResult{
			TaskKey:    key,
			State:      "running",
			Progress:   0,
			ErrorMsg:   "",
			DurationMs: time.Since(start).Milliseconds(),
		}, nil
	case out := <-ch:
		dur := time.Since(start).Milliseconds()
		if out.info != nil {
			return taskInfoResult(key, out.info, dur), nil
		}
		if ctx.Err() != nil || errors.Is(out.err, context.Canceled) || errors.Is(out.err, context.DeadlineExceeded) {
			return &TaskResult{
				TaskKey:    key,
				State:      "running",
				Progress:   0,
				ErrorMsg:   "",
				DurationMs: dur,
			}, nil
		}
		if out.err != nil {
			return nil, errs.FromError(out.err)
		}
		return &TaskResult{
			TaskKey:    key,
			State:      "running",
			Progress:   0,
			ErrorMsg:   "",
			DurationMs: dur,
		}, nil
	}
}

// taskFromRef оборачивает MoRef задачи в object.Task.
func taskFromRef(s *session.Session, ref types.ManagedObjectReference) *object.Task {
	return object.NewTask(s.Vim, ref)
}
