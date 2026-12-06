package nntppool

import (
	"bufio"
	"bytes"
	"context"
	"io"
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// A server that stops sending in the middle of an article. The client reads EOF
// there, yet the socket can still take writes, as a TCP socket does until the
// peer's reset arrives (on macOS a write right after the peer closed succeeds).
// The connection must be retired at that EOF: kept, it took the next request and
// its fresh-connection retries too, because the pool still held it.
func TestReadEOFRetiresTheConnection(t *testing.T) {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = ln.Close() }()

	article := yencSinglePart(bytes.Repeat([]byte("article "), 8192), "part.bin")
	var conns atomic.Int32
	serve := func(conn net.Conn) {
		defer func() { _ = conn.Close() }()
		_, _ = conn.Write([]byte("200 ready\r\n"))
		lines := bufio.NewReader(conn)
		for {
			line, err := lines.ReadString('\n')
			if err != nil {
				return
			}
			switch {
			case strings.HasPrefix(line, "BODY <cut@test>"):
				// Half the article, then no more bytes; commands are still read.
				_, _ = conn.Write(article[:len(article)/2])
				_ = conn.(*net.TCPConn).CloseWrite()
			case strings.HasPrefix(line, "BODY "):
				_, _ = conn.Write(article)
			}
		}
	}
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			conns.Add(1)
			go serve(conn)
		}
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c, err := NewClient(ctx, []Provider{{Host: ln.Addr().String(), Connections: 1, SkipPing: true}})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = c.Close() }()

	if _, err := c.BodyStream(ctx, "cut@test", io.Discard); err == nil {
		t.Fatal("an article cut off in the middle was reported complete")
	}
	if _, err := c.BodyStream(ctx, "present@test", io.Discard); err != nil {
		t.Fatalf("the next article failed on the provider that is still up: %v", err)
	}
	if got := conns.Load(); got != 2 {
		t.Fatalf("connections = %d, want 2: the next article needs a fresh one", got)
	}
}
