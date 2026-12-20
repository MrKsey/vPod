// Package events reads the host event log (read-only).
package events

import (
	"context"
	"reflect"
	"sort"
	"strings"
	"time"

	"github.com/vmware/govmomi/event"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// Event is one entry of events.query.
type Event struct {
	Key      int64   `json:"key"`
	TsMs     int64   `json:"tsMs"`
	Type     string  `json:"type"`
	Severity string  `json:"severity"`
	Message  string  `json:"message"`
	VmMor    *string `json:"vmMor"`
	UserName string  `json:"userName"`
}

// QueryResult is the data of events.query.
type QueryResult struct {
	Events []Event `json:"events"`
}

func eventTypeName(ev types.BaseEvent) string {
	t := reflect.TypeOf(ev)
	for t != nil && t.Kind() == reflect.Ptr {
		t = t.Elem()
	}
	if t == nil {
		return ""
	}
	return t.Name()
}

func normalizeSeverity(cat string) string {
	switch strings.ToLower(strings.TrimSpace(cat)) {
	case "error", "warning", "info":
		return strings.ToLower(strings.TrimSpace(cat))
	}
	return "info"
}

func severityRank(s string) int {
	switch s {
	case "error":
		return 2
	case "warning":
		return 1
	}
	return 0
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

// Query returns events newer than sinceMs. ESXi 6.7 does not implement
// QueryEvents, so the code falls back to a history collector.
func Query(ctx context.Context, s *session.Session, sinceMs int64, limit int, minSeverity string) (*QueryResult, []string, error) {
	warnings := []string{}
	out := &QueryResult{Events: []Event{}}

	sev := strings.ToLower(strings.TrimSpace(minSeverity))
	if sev == "" {
		sev = "info"
	}
	if sev != "info" && sev != "warning" && sev != "error" {
		return nil, nil, errs.New(errs.CodeInternal, "invalid minSeverity: "+minSeverity, "allowed: info, warning, error", false, nil)
	}
	if limit <= 0 {
		limit = 100
	}
	if limit > 1000 {
		limit = 1000
	}
	now := time.Now()
	begin := now.Add(-24 * time.Hour)
	if sinceMs > 0 {
		begin = time.UnixMilli(sinceMs)
	}
	if !begin.Before(now) {
		return out, []string{"sinceMs is in the future: no events"}, nil
	}

	em := event.NewManager(s.Vim)
	filter := types.EventFilterSpec{
		Time: &types.EventFilterSpecByTime{BeginTime: &begin, EndTime: &now},
	}
	raw, err := em.QueryEvents(ctx, filter)
	if err != nil {
		if isFatal(err) {
			return nil, warnings, errs.FromError(err)
		}
		warnings = append(warnings, "QueryEvents is unavailable ("+string(errs.CodeOf(err))+"), using HistoryCollector")
		hc, cerr := em.CreateCollectorForEvents(ctx, filter)
		if cerr != nil {
			if isFatal(cerr) {
				return nil, warnings, errs.FromError(cerr)
			}
			return nil, warnings, errs.FromError(cerr)
		}
		// HistoryCollector отдаёт события от старых к новым, поэтому читаем
		// всё окно (с ограничением), а затем сортируем по времени вниз.
		const maxScan = 5000
		const pageSize = 500
		raw = []types.BaseEvent{}
		for len(raw) < maxScan {
			batch, rerr := hc.ReadNextEvents(ctx, pageSize)
			if rerr != nil {
				if isFatal(rerr) {
					destroyCollector(hc)
					return nil, warnings, errs.FromError(rerr)
				}
				warnings = append(warnings, "ReadNextEvents: "+shortErr(rerr))
				break
			}
			if len(batch) == 0 {
				break
			}
			raw = append(raw, batch...)
		}
		destroyCollector(hc)
		if len(raw) >= maxScan {
			warnings = append(warnings, "the window contains more than 5000 events: only the first 5000 were processed; reduce sinceMs")
		}
	}

	sort.SliceStable(raw, func(i, j int) bool {
		ei, ej := raw[i].GetEvent(), raw[j].GetEvent()
		if ei == nil || ej == nil {
			return false
		}
		if ei.CreatedTime.Equal(ej.CreatedTime) {
			return ei.Key > ej.Key
		}
		return ei.CreatedTime.After(ej.CreatedTime)
	})

	for _, ev := range raw {
		base := ev.GetEvent()
		if base == nil {
			continue
		}
		cat := "info"
		if c, cerr := em.EventCategory(ctx, ev); cerr == nil {
			cat = normalizeSeverity(c)
		}
		if severityRank(cat) < severityRank(sev) {
			continue
		}
		typ := eventTypeName(ev)
		msg := base.FullFormattedMessage
		if msg == "" {
			msg = typ
		}
		item := Event{
			Key:      int64(base.Key),
			TsMs:     base.CreatedTime.UnixMilli(),
			Type:     typ,
			Severity: cat,
			Message:  msg,
			UserName: base.UserName,
		}
		if base.Vm != nil && base.Vm.Vm.Value != "" {
			v := base.Vm.Vm.Value
			item.VmMor = &v
		}
		out.Events = append(out.Events, item)
		if len(out.Events) >= limit {
			break
		}
	}
	if len(out.Events) == 0 {
		warnings = append(warnings, "no events found for the specified period")
	}
	return out, warnings, nil
}

func destroyCollector(hc *event.HistoryCollector) {
	if hc == nil {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = hc.Destroy(ctx)
}
