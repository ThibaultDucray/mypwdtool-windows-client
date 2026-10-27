// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Thibault Ducray
//
// This file is part of MyPwdTool's open-source sync/encryption core — see
// LICENSE-SYNC-CRYPTO.md at the repo root and https://mypwdtool.com/open-source/.
// The rest of this application is proprietary and NOT covered by this license.

package main

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"net"
	"testing"
	"time"
)

func frame(t *testing.T, v any) []byte {
	t.Helper()
	payload, err := json.Marshal(v)
	if err != nil {
		t.Fatalf("marshal: %v", err)
	}
	lenBuf := make([]byte, 4)
	binary.LittleEndian.PutUint32(lenBuf, uint32(len(payload)))
	return append(lenBuf, payload...)
}

// Matches NativeHostFraming.readMessage/writeMessage's own round-trip behavior exactly — see
// shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/nativehost/NativeHostWire.kt.
func TestReadWriteMessageRoundTrip(t *testing.T) {
	var buf bytes.Buffer
	payload := []byte(`{"action":"ping"}`)
	if err := writeMessage(&buf, payload); err != nil {
		t.Fatalf("writeMessage: %v", err)
	}
	got, ok := readMessage(&buf)
	if !ok {
		t.Fatal("readMessage reported not ok")
	}
	if !bytes.Equal(got, payload) {
		t.Fatalf("got %q, want %q", got, payload)
	}
}

func TestReadMessageRejectsOversizedLength(t *testing.T) {
	lenBuf := make([]byte, 4)
	binary.LittleEndian.PutUint32(lenBuf, uint32(maxMessageBytes))
	if _, ok := readMessage(bytes.NewReader(lenBuf)); ok {
		t.Fatal("expected readMessage to reject a length >= maxMessageBytes")
	}
}

// No desktopApp listening on the loopback port — must return the documented app_not_running
// error shape, same as the old Kotlin Main.kt's forwardToApp catch-all.
func TestForwardToAppWhenNothingListening(t *testing.T) {
	resp := forwardToApp([]byte(`{"action":"ping"}`))
	var got map[string]string
	if err := json.Unmarshal(resp, &got); err != nil {
		t.Fatalf("unmarshal response: %v", err)
	}
	if got["error"] != "app_not_running" {
		t.Fatalf("got %v, want error=app_not_running", got)
	}
}

// Spins up a fake desktopApp listener on the real protocol port and asserts: the auth token is
// injected into the forwarded message, the original fields are preserved, and the fake server's
// response is relayed back unchanged — the exact contract NativeHostSocketServer.kt relies on.
func TestForwardToAppInjectsAuthTokenAndRelaysResponse(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:"+appPort)
	if err != nil {
		t.Skipf("could not bind 127.0.0.1:%s (port in use?): %v", appPort, err)
	}
	defer ln.Close()

	received := make(chan map[string]any, 1)
	go func() {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		req, ok := readMessage(conn)
		if !ok {
			return
		}
		var msg map[string]any
		_ = json.Unmarshal(req, &msg)
		received <- msg
		_ = writeMessage(conn, []byte(`{"ok":true}`))
	}()

	resp := forwardToApp([]byte(`{"action":"ping"}`))

	var got map[string]any
	select {
	case got = <-received:
	case <-time.After(3 * time.Second):
		t.Fatal("fake server never received a request")
	}
	if got[authTokenKey] != authToken {
		t.Fatalf("auth token not injected: %v", got)
	}
	if got["action"] != "ping" {
		t.Fatalf("original field lost: %v", got)
	}

	var parsed map[string]bool
	if err := json.Unmarshal(resp, &parsed); err != nil {
		t.Fatalf("unmarshal relayed response: %v", err)
	}
	if !parsed["ok"] {
		t.Fatalf("relayed response mismatch: %s", resp)
	}
}
