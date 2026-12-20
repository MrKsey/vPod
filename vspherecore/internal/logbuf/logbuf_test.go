package logbuf

import (
	"strings"
	"testing"
)

func TestRingAndDrain(t *testing.T) {
	b := New(3)
	for i := 0; i < 5; i++ {
		b.Info("line %d", i)
	}
	lines, next := b.Drain(0)
	if len(lines) != 3 {
		t.Fatalf("expected 3 lines, got %d", len(lines))
	}
	if next != 5 {
		t.Fatalf("nextSeq: %d", next)
	}
	if lines[0].Seq != 3 || lines[2].Seq != 5 {
		t.Fatalf("unexpected seqs: %+v", lines)
	}
	more, next2 := b.Drain(next)
	if len(more) != 0 || next2 != 5 {
		t.Fatalf("expected no new lines, got %d next=%d", len(more), next2)
	}
}

func TestSecretsNeverLogged(t *testing.T) {
	b := New(10)
	b.AddSecret("P@ssw0rd!xyz")
	b.Info("login with P@ssw0rd!xyz ok")
	b.Warn("password=P@ssw0rd!xyz cookie=vmware_soap_session=abc")
	lines, _ := b.Drain(0)
	for _, l := range lines {
		if strings.Contains(l.Message, "P@ssw0rd!xyz") {
			t.Fatalf("secret leaked: %s", l.Message)
		}
	}
	b.RemoveSecret("P@ssw0rd!xyz")
	b.Info("after remove: P@ssw0rd!xyz")
	lines, _ = b.Drain(lines[len(lines)-1].Seq)
	if !strings.Contains(lines[0].Message, "P@ssw0rd!xyz") {
		t.Fatalf("expected secret to be logged after RemoveSecret: %s", lines[0].Message)
	}
	if strings.Contains(Sanitize("cookie=abc123"), "abc123") {
		t.Fatalf("Sanitize failed")
	}
}

func TestSetMaxDefault(t *testing.T) {
	old := Default().max
	SetMax(7)
	if Default().max != 7 {
		t.Fatalf("SetMax failed")
	}
	SetMax(old)
}
