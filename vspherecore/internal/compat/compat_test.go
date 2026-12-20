package compat

import "testing"

func TestParseVersion(t *testing.T) {
	maj, min := ParseVersion("6.7.0")
	if maj != 6 || min != 7 {
		t.Fatalf("6.7.0 -> %d.%d", maj, min)
	}
	maj, min = ParseVersion("5.0")
	if maj != 5 || min != 0 {
		t.Fatalf("5.0 -> %d.%d", maj, min)
	}
	maj, min = ParseVersion("")
	if maj != 0 || min != 0 {
		t.Fatalf("empty -> %d.%d", maj, min)
	}
}

func TestAtLeast(t *testing.T) {
	cases := []struct {
		have, min string
		want      bool
	}{
		{"6.7.3", "6.5", true},
		{"6.5.0", "6.5", true},
		{"6.0", "6.5", false},
		{"7.0.3", "7.0.3.0", true},
		{"7.0.2", "7.0.3.0", false},
		{"5.0.0", "5.0", true},
		{"", "5.0", false},
	}
	for _, tc := range cases {
		if got := AtLeast(tc.have, tc.min); got != tc.want {
			t.Errorf("AtLeast(%q,%q)=%v want %v", tc.have, tc.min, got, tc.want)
		}
	}
}

func TestSupportedAndMinFor(t *testing.T) {
	if v, ok := MinFor("HostCertificateManager"); !ok || v != "7.0.0" {
		t.Fatalf("MinFor(HostCertificateManager)=%q,%v", v, ok)
	}
	if Supported("6.7.3", "HostCertificateManager") {
		t.Fatalf("6.7 must not support HostCertificateManager")
	}
	if !Supported("7.0.3", "HostCertificateManager") {
		t.Fatalf("7.0 must support HostCertificateManager")
	}
	if Supported("4.1", "HostAccessManager.ChangeLockdownMode") {
		t.Fatalf("4.1 must not support ChangeLockdownMode")
	}
	if !Supported("5.0", "HostAccessManager.ChangeLockdownMode") {
		t.Fatalf("5.0 must support ChangeLockdownMode")
	}
	if !Supported("6.7.3", "HostAccessManager.ChangeLockdownMode") {
		t.Fatalf("6.7 must support ChangeLockdownMode")
	}
	if Supported("6.0", "TaskManager.CreateCollectorForTasks") {
		t.Fatalf("6.0 must not support CreateCollectorForTasks")
	}
	if !Supported("6.5", "TaskManager.CreateCollectorForTasks") {
		t.Fatalf("6.5 must support CreateCollectorForTasks")
	}
	if v, ok := MinFor("VirtualMachine.CreateScreenshot"); !ok || v != "4.0" {
		t.Fatalf("MinFor(VirtualMachine.CreateScreenshot)=%q,%v", v, ok)
	}
	if v, ok := MinFor("VirtualMachine.CreateScreenshot_Task"); !ok || v != "4.0" {
		t.Fatalf("MinFor(VirtualMachine.CreateScreenshot_Task)=%q,%v", v, ok)
	}
	if !Supported("6.7.3", "VirtualMachine.CreateScreenshot") {
		t.Fatalf("6.7 must support CreateScreenshot")
	}
	if Supported("3.5", "VirtualMachine.CreateScreenshot") {
		t.Fatalf("3.5 must not support CreateScreenshot")
	}
	if !Supported("7.0.0", "VirtualMachine.CreateScreenshot") {
		t.Fatalf("7.0 must support CreateScreenshot")
	}
	if _, ok := MinFor("no.such.feature"); ok {
		t.Fatalf("unknown feature must not be in registry")
	}
	if !Supported("6.7.3", "no.such.feature") {
		t.Fatalf("unknown feature must be allowed")
	}
}
