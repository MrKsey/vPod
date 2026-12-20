package perf

import (
	"testing"

	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

func TestNormalizeUnit(t *testing.T) {
	cases := map[string]string{
		"percent":            "pct",
		"megaHertz":          "mhz",
		"megaBytes":          "mb",
		"kiloBytes":          "kb",
		"millisecond":        "ms",
		"bytesPerSecond":     "bps",
		"kiloBytesPerSecond": "kbps",
		"second":             "s",
		"unknownUnit":        "unknownUnit",
	}
	for in, want := range cases {
		if got := normalizeUnit(in); got != want {
			t.Fatalf("normalizeUnit(%q)=%q want %q", in, got, want)
		}
	}
}

func TestPickInstance(t *testing.T) {
	if inst, ok := pickInstance(map[string]bool{"": true, "0": true}); !ok || inst != "" {
		t.Fatalf("aggregate instance must win")
	}
	if inst, ok := pickInstance(map[string]bool{"2": true, "1": true}); !ok || inst != "1" {
		t.Fatalf("expected first sorted instance, got %q", inst)
	}
	if _, ok := pickInstance(nil); ok {
		t.Fatalf("empty set must fail")
	}
}

func TestResolveEntity(t *testing.T) {
	s := &session.Session{HostRef: types.ManagedObjectReference{Type: "HostSystem", Value: "ha-host"}}
	ref, err := ResolveEntity(s, "HostSystem", "")
	if err != nil || ref.Value != "ha-host" {
		t.Fatalf("host default: %+v %v", ref, err)
	}
	ref, err = ResolveEntity(s, "", "vm-42")
	if err != nil || ref.Type != "VirtualMachine" || ref.Value != "vm-42" {
		t.Fatalf("vm by prefix: %+v %v", ref, err)
	}
	ref, err = ResolveEntity(s, "HostSystem", "host-9")
	if err != nil || ref.Value != "host-9" {
		t.Fatalf("host explicit: %+v %v", ref, err)
	}
	if _, err := ResolveEntity(s, "ClusterComputeResource", "domain-c1"); err == nil || errs.CodeOf(err) != errs.CodePropertyNotFound {
		t.Fatalf("unsupported type: %v", err)
	}
	if _, err := ResolveEntity(s, "VirtualMachine", ""); err == nil {
		t.Fatalf("missing vm id must fail")
	}
}
