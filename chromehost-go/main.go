// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Thibault Ducray
//
// This file is part of MyPwdTool's open-source sync/encryption core — see
// LICENSE-SYNC-CRYPTO.md at the repo root and https://mypwdtool.com/open-source/.
// The rest of this application is proprietary and NOT covered by this license.

// Go replacement for the Kotlin/JVM :chromeHost module (see fr.tducray.mypwdtool.chromehost.Main
// in the old module, kept in the repo until this is verified end-to-end on real Windows+Chrome).
// Chrome/Edge/Firefox all launch this process directly as the registered native-messaging host —
// the Kotlin version required a system-installed JRE to even start, which a genuinely clean
// Windows machine (reproduced live in Windows Sandbox, and the original customer report) doesn't
// have, since the main desktopApp bundles its OWN JRE via jpackage but :chromeHost never did.
// This binary has no runtime dependency at all: a single static executable, no JRE, no PATH
// lookups, same near-instant startup Chrome expects since it spawns this process fresh per
// sendNativeMessage call (confirmed against background.js, which never uses the persistent-port
// connectNative API — see the old Main.kt's own doc comment).
//
// Wire protocol is unchanged and must stay byte-for-byte compatible with
// shared/src/jvmMain/kotlin/fr/tducray/mypwdtool/nativehost/NativeHostWire.kt +
// NativeHostProtocol.kt, since the desktopApp's NativeHostSocketServer (still Kotlin) is the
// other end of the loopback socket and the Chrome extension is the other end of stdio:
//   - Chrome's native-messaging framing: 4-byte little-endian length prefix + UTF-8 JSON.
//   - The loopback TCP socket to 127.0.0.1:51837 reuses that exact same framing.
//   - A shared, non-cryptographic auth token ("_authToken") is injected into every forwarded
//     message — see NativeHostProtocol.kt's doc comment for why this is only a same-machine
//     sanity check, not a real security boundary (that's the desktopApp's own pairing-approval
//     gate on first connection).
package main

import (
	"bufio"
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"os"
	"time"
)

const (
	authTokenKey    = "_authToken"
	authToken       = "mypwdtool-kotlin-chromehost-v1-3e91fa7c"
	appPort         = "51837"
	maxMessageBytes = 10 * 1024 * 1024
)

// readMessage mirrors NativeHostFraming.readMessage: a 4-byte little-endian length prefix
// followed by that many bytes. Returns ok=false on EOF, a short read, or an out-of-range length
// (treated as "stop", same as the Kotlin version returning null to break its read loop).
func readMessage(r io.Reader) (data []byte, ok bool) {
	lenBuf := make([]byte, 4)
	if _, err := io.ReadFull(r, lenBuf); err != nil {
		return nil, false
	}
	length := binary.LittleEndian.Uint32(lenBuf)
	if length == 0 || length >= maxMessageBytes {
		return nil, false
	}
	buf := make([]byte, length)
	if _, err := io.ReadFull(r, buf); err != nil {
		return nil, false
	}
	return buf, true
}

func writeMessage(w io.Writer, b []byte) error {
	lenBuf := make([]byte, 4)
	binary.LittleEndian.PutUint32(lenBuf, uint32(len(b)))
	if _, err := w.Write(lenBuf); err != nil {
		return err
	}
	_, err := w.Write(b)
	return err
}

func encodeError(code string) []byte {
	b, _ := json.Marshal(map[string]string{"error": code})
	return b
}

// forwardToApp mirrors the old Main.kt's forwardToApp exactly: decode, inject the shared auth
// token, re-encode, open a fresh loopback socket per request (nothing gained by persisting a
// connection across messages — Chrome's own protocol is already a blocking request/response
// loop), and relay the response bytes straight back.
func forwardToApp(requestBytes []byte) []byte {
	var msg map[string]interface{}
	if err := json.Unmarshal(requestBytes, &msg); err != nil || msg == nil {
		msg = map[string]interface{}{}
	}
	msg[authTokenKey] = authToken
	authedBytes, err := json.Marshal(msg)
	if err != nil {
		return encodeError("app_not_running")
	}

	conn, err := net.DialTimeout("tcp", "127.0.0.1:"+appPort, 2*time.Second)
	if err != nil {
		return encodeError("app_not_running")
	}
	defer conn.Close()

	if err := writeMessage(conn, authedBytes); err != nil {
		return encodeError("app_not_running")
	}

	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	resp, ok := readMessage(conn)
	if !ok {
		return encodeError("no_response")
	}
	return resp
}

func main() {
	stdin := bufio.NewReader(os.Stdin)
	stdout := os.Stdout

	for {
		reqBytes, ok := readMessage(stdin)
		if !ok {
			break
		}
		respBytes := safeForward(reqBytes)
		if err := writeMessage(stdout, respBytes); err != nil {
			break
		}
	}
}

// safeForward guards against a panic anywhere in forwardToApp surfacing as a crashed process
// (which Chrome would report the same way as a launch failure) instead of the documented
// "app_not_running" JSON error shape the extension already knows how to handle.
func safeForward(requestBytes []byte) (result []byte) {
	defer func() {
		if r := recover(); r != nil {
			result = encodeError("app_not_running")
		}
	}()
	return forwardToApp(requestBytes)
}
