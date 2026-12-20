// Package perf reads performance counters: counter dictionary (cached),
// available metrics and QueryPerf series.
package perf

import (
	"context"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/vmware/govmomi/performance"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// CounterDef is one entry of perf.counters.
type CounterDef struct {
	Key       int32  `json:"key"`
	Name      string `json:"name"`
	Group     string `json:"group"`
	Unit      string `json:"unit"`
	Rollup    string `json:"rollup"`
	StatsType string `json:"statsType"`
}

// CountersResult is the data of perf.counters.
type CountersResult struct {
	Counters []CounterDef `json:"counters"`
}

// AvailableResult is the data of perf.available.
type AvailableResult struct {
	Counters []string `json:"counters"`
}

// Series is one returned metric series. Points are [timestampMs, value];
// value is null when the host reported no data for that sample.
type Series struct {
	Counter  string   `json:"counter"`
	Instance string   `json:"instance"`
	Unit     string   `json:"unit"`
	Points   [][2]any `json:"points"`
}

// Missing describes a counter that could not be returned.
type Missing struct {
	Counter string `json:"counter"`
	Reason  string `json:"reason"`
}

// QueryResult is the data of perf.query.
type QueryResult struct {
	Series  []Series  `json:"series"`
	Missing []Missing `json:"missing"`
}

// QueryRequest is the typed args of perf.query.
type QueryRequest struct {
	EntityType  string
	EntityID    string
	Counters    []string
	StartMs     int64
	EndMs       int64
	IntervalSec int
}

type counterEntry struct {
	vim  any // *vim25.Client, compared by pointer identity
	defs []CounterDef
	info []types.PerfCounterInfo
}

var (
	cacheMu sync.Mutex
	cache   = map[string]*counterEntry{}
)

func fetchCounters(ctx context.Context, s *session.Session, refresh bool) (*counterEntry, error) {
	cacheMu.Lock()
	if e, ok := cache[s.HostID]; ok && e.vim == any(s.Vim) && !refresh {
		cacheMu.Unlock()
		return e, nil
	}
	cacheMu.Unlock()

	pm := performance.NewManager(s.Vim)
	info, err := pm.CounterInfo(ctx)
	if err != nil {
		return nil, errs.FromError(err)
	}
	defs := make([]CounterDef, 0, len(info))
	for _, ci := range info {
		group, unit := "", ""
		if ci.GroupInfo != nil {
			if ed := ci.GroupInfo.GetElementDescription(); ed != nil {
				group = ed.Key
			}
		}
		if ci.UnitInfo != nil {
			if ed := ci.UnitInfo.GetElementDescription(); ed != nil {
				unit = ed.Key
			}
		}
		defs = append(defs, CounterDef{
			Key:       ci.Key,
			Name:      ci.Name(),
			Group:     group,
			Unit:      unit,
			Rollup:    string(ci.RollupType),
			StatsType: string(ci.StatsType),
		})
	}
	sort.Slice(defs, func(i, j int) bool { return defs[i].Name < defs[j].Name })
	e := &counterEntry{vim: any(s.Vim), defs: defs, info: info}
	cacheMu.Lock()
	cache[s.HostID] = e
	cacheMu.Unlock()
	return e, nil
}

// Invalidate drops the cached counter dictionary for a host.
func Invalidate(hostID string) {
	cacheMu.Lock()
	delete(cache, hostID)
	cacheMu.Unlock()
}

func byNameMap(e *counterEntry) map[string]*types.PerfCounterInfo {
	out := make(map[string]*types.PerfCounterInfo, len(e.info))
	for i := range e.info {
		ci := &e.info[i]
		out[ci.Name()] = ci
	}
	return out
}

// Counters returns perf.counters. The counter dictionary is cached per host.
func Counters(ctx context.Context, s *session.Session, refresh bool) (*CountersResult, []string, error) {
	e, err := fetchCounters(ctx, s, refresh)
	if err != nil {
		return nil, nil, err
	}
	out := make([]CounterDef, len(e.defs))
	copy(out, e.defs)
	warnings := []string{}
	if len(out) == 0 {
		warnings = append(warnings, "the host returned no performance counters")
	}
	return &CountersResult{Counters: out}, warnings, nil
}

// ResolveEntity maps entityType/entityId to a MoRef.
func ResolveEntity(s *session.Session, entityType, entityID string) (types.ManagedObjectReference, error) {
	t := strings.TrimSpace(entityType)
	id := strings.TrimSpace(entityID)
	if t == "" && id != "" {
		switch {
		case strings.HasPrefix(id, "vm-"):
			t = "VirtualMachine"
		case strings.HasPrefix(id, "host-"):
			t = "HostSystem"
		}
	}
	if t == "" {
		return types.ManagedObjectReference{}, errs.New(errs.CodePropertyNotFound, "entityType is empty", "specify entityType=HostSystem|VirtualMachine", false, nil)
	}
	switch t {
	case "HostSystem":
		if id == "" || id == "host" || id == "self" {
			return s.HostRefOrErr()
		}
		if s.HostRef.Value != "" && id == s.HostRef.Value {
			return s.HostRef, nil
		}
		return types.ManagedObjectReference{Type: "HostSystem", Value: id}, nil
	case "VirtualMachine":
		if id == "" {
			return types.ManagedObjectReference{}, errs.New(errs.CodePropertyNotFound, "virtual machine entityId is empty", "specify a MoRef like vm-123", false, nil)
		}
		return types.ManagedObjectReference{Type: "VirtualMachine", Value: id}, nil
	}
	return types.ManagedObjectReference{}, errs.New(errs.CodePropertyNotFound, "unsupported entityType: "+t, "HostSystem and VirtualMachine are supported", false, nil)
}

// Available returns perf.available (interval 20 s).
func Available(ctx context.Context, s *session.Session, entityType, entityID string) (*AvailableResult, []string, error) {
	ref, err := ResolveEntity(s, entityType, entityID)
	if err != nil {
		return nil, nil, err
	}
	e, err := fetchCounters(ctx, s, false)
	if err != nil {
		return nil, nil, err
	}
	byKey := make(map[int32]*types.PerfCounterInfo, len(e.info))
	for i := range e.info {
		byKey[e.info[i].Key] = &e.info[i]
	}
	pm := performance.NewManager(s.Vim)
	ml, err := pm.AvailableMetric(ctx, ref, 20)
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	set := map[string]struct{}{}
	for _, id := range ml {
		if ci, ok := byKey[id.CounterId]; ok {
			set[ci.Name()] = struct{}{}
		}
	}
	out := make([]string, 0, len(set))
	for n := range set {
		out = append(out, n)
	}
	sort.Strings(out)
	warnings := []string{}
	if len(out) == 0 {
		warnings = append(warnings, "AvailableMetric is empty: the entity is powered off or reports no metrics")
	}
	return &AvailableResult{Counters: out}, warnings, nil
}

// pickInstance selects the aggregate instance ("") or the first sorted one.
func pickInstance(instances map[string]bool) (string, bool) {
	if len(instances) == 0 {
		return "", false
	}
	if instances[""] {
		return "", true
	}
	keys := make([]string, 0, len(instances))
	for k := range instances {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys[0], true
}

// normalizeUnit maps vSphere unit keys to the short units used in the contract.
func normalizeUnit(key string) string {
	switch key {
	case "percent":
		return "pct"
	case "megaHertz":
		return "mhz"
	case "kiloHertz":
		return "khz"
	case "hertz":
		return "hz"
	case "megaBytes":
		return "mb"
	case "kiloBytes":
		return "kb"
	case "bytes":
		return "bytes"
	case "millisecond":
		return "ms"
	case "microsecond":
		return "us"
	case "second":
		return "s"
	case "bytesPerSecond":
		return "bps"
	case "kiloBytesPerSecond":
		return "kbps"
	case "megaBytesPerSecond":
		return "mbps"
	case "watt":
		return "w"
	case "celsius":
		return "c"
	case "ampere":
		return "a"
	case "volt":
		return "v"
	case "rpm":
		return "rpm"
	case "joule":
		return "j"
	case "number":
		return "count"
	}
	return key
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

func isFatal(err error) bool {
	switch errs.CodeOf(err) {
	case errs.CodeCancelled, errs.CodeTimeout, errs.CodeSessionExpired,
		errs.CodeAuthFailed, errs.CodeAuthLocked, errs.CodeNetworkUnreachable,
		errs.CodeTLSHandshake, errs.CodeTLSUntrusted, errs.CodeTLSPinMismatch:
		return true
	}
	return false
}

// Query returns perf.query.
func Query(ctx context.Context, s *session.Session, req QueryRequest) (*QueryResult, []string, error) {
	warnings := []string{}
	out := &QueryResult{Series: []Series{}, Missing: []Missing{}}
	ref, err := ResolveEntity(s, req.EntityType, req.EntityID)
	if err != nil {
		return nil, nil, err
	}
	if len(req.Counters) == 0 {
		return nil, nil, errs.New(errs.CodeInternal, "counters is empty", "specify at least one counter", false, nil)
	}
	interval := int32(req.IntervalSec)
	if interval == 0 {
		interval = 20
	}
	if interval != 20 && interval != 300 {
		return nil, nil, errs.New(errs.CodeInternal, fmt.Sprintf("unsupported intervalSec: %d", interval), "allowed values: 20 or 300", false, nil)
	}
	end := time.Now()
	if req.EndMs > 0 {
		end = time.UnixMilli(req.EndMs)
	}
	start := end.Add(-time.Hour)
	if req.StartMs > 0 {
		start = time.UnixMilli(req.StartMs)
	}
	if !start.Before(end) {
		return nil, nil, errs.New(errs.CodeInternal, "startMs must be less than endMs", "check the query interval", false, nil)
	}

	entry, err := fetchCounters(ctx, s, false)
	if err != nil {
		return nil, nil, err
	}
	byName := byNameMap(entry)
	byKey := make(map[int32]*types.PerfCounterInfo, len(entry.info))
	for i := range entry.info {
		byKey[entry.info[i].Key] = &entry.info[i]
	}

	pm := performance.NewManager(s.Vim)
	avail, aerr := pm.AvailableMetric(ctx, ref, interval)
	forceDirect := false
	if aerr != nil {
		mapped := errs.FromError(aerr)
		if isFatal(aerr) {
			return nil, warnings, mapped
		}
		low := strings.ToLower(aerr.Error())
		if interval == 300 || strings.Contains(low, "intervalid") || mapped.Code == errs.CodeUnsupportedVersion {
			return nil, warnings, errs.New(errs.CodeUnsupportedVersion,
				fmt.Sprintf("interval %d s is not supported by the host: %s", interval, shortErr(aerr)),
				"use intervalSec=20 (on ESXi 6.7 historical 300 s intervals are unavailable)",
				false,
				map[string]any{"intervalSec": int(interval)})
		}
		warnings = append(warnings, "AvailableMetric is unavailable: "+shortErr(aerr))
		forceDirect = true
	} else if len(avail) == 0 {
		forceDirect = true
		warnings = append(warnings, "AvailableMetric is empty: falling back to a direct query (the entity may be powered off)")
	}

	availSet := map[string]map[string]bool{}
	if !forceDirect {
		for _, id := range avail {
			ci, ok := byKey[id.CounterId]
			if !ok {
				continue
			}
			name := ci.Name()
			if availSet[name] == nil {
				availSet[name] = map[string]bool{}
			}
			availSet[name][id.Instance] = true
		}
	}

	ids := make([]types.PerfMetricId, 0, len(req.Counters))
	selected := map[string]bool{}
	for _, name := range req.Counters {
		ci, ok := byName[name]
		if !ok {
			out.Missing = append(out.Missing, Missing{Counter: name, Reason: "counter not found in CounterInfoByName"})
			continue
		}
		inst := ""
		if !forceDirect {
			i, ok := pickInstance(availSet[name])
			if !ok {
				out.Missing = append(out.Missing, Missing{Counter: name, Reason: "not available for entity (AvailableMetric)"})
				continue
			}
			inst = i
		}
		ids = append(ids, types.PerfMetricId{CounterId: ci.Key, Instance: inst})
		selected[name] = true
	}
	if len(ids) == 0 {
		return out, warnings, nil
	}

	spec := types.PerfQuerySpec{
		Entity:     ref,
		StartTime:  &start,
		EndTime:    &end,
		IntervalId: interval,
		MetricId:   ids,
	}
	raw, err := pm.Query(ctx, []types.PerfQuerySpec{spec})
	if err != nil {
		return nil, warnings, errs.FromError(err)
	}
	seen := map[string]bool{}
	nullPoints := 0
	for _, b := range raw {
		em, ok := b.(*types.PerfEntityMetric)
		if !ok {
			continue
		}
		for _, vb := range em.Value {
			srs, ok := vb.(*types.PerfMetricIntSeries)
			if !ok {
				continue
			}
			ci, ok := byKey[srs.Id.CounterId]
			if !ok {
				continue
			}
			name := ci.Name()
			unitKey := ""
			if ci.UnitInfo != nil {
				if ed := ci.UnitInfo.GetElementDescription(); ed != nil {
					unitKey = ed.Key
				}
			}
			points := make([][2]any, 0, len(srs.Value))
			for i, v := range srs.Value {
				if i >= len(em.SampleInfo) {
					break
				}
				ts := em.SampleInfo[i].Timestamp.UnixMilli()
				if v < 0 {
					// Отрицательное значение в vSphere означает отсутствие данных.
					points = append(points, [2]any{ts, nil})
					nullPoints++
					continue
				}
				val := float64(v)
				if unitKey == "percent" {
					val = val / 100.0
				}
				points = append(points, [2]any{ts, val})
			}
			out.Series = append(out.Series, Series{
				Counter:  name,
				Instance: srs.Id.Instance,
				Unit:     normalizeUnit(unitKey),
				Points:   points,
			})
			seen[name] = true
		}
	}
	for name := range selected {
		if !seen[name] {
			out.Missing = append(out.Missing, Missing{Counter: name, Reason: "no series in QueryPerf response"})
		}
	}
	if nullPoints > 0 {
		warnings = append(warnings, fmt.Sprintf("%d missing points in series (null values)", nullPoints))
	}
	if len(out.Series) == 0 {
		warnings = append(warnings, "QueryPerf returned no data for the specified interval")
	}
	return out, warnings, nil
}
