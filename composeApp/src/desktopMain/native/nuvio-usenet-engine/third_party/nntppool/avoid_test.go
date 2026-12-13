package nntppool

import (
	"bytes"
	"context"
	"net"
	"sync/atomic"
	"testing"
	"time"
)

func TestAvoidedProviderIsTriedLast(t *testing.T) {
	var counts [2]atomic.Int64
	factory := func(idx int) ConnFactory {
		return func(ctx context.Context) (net.Conn, error) {
			client, server := net.Pipe()
			go func() {
				_, _ = server.Write([]byte("200 server ready\r\n"))
				buf := make([]byte, 4096)
				for {
					n, err := server.Read(buf)
					if err != nil {
						return
					}
					if bytes.Contains(buf[:n], []byte("STAT")) {
						counts[idx].Add(1)
					}
					_, _ = server.Write([]byte("223 0 <id@test>\r\n"))
				}
			}()
			return client, nil
		}
	}
	c, err := NewClient(context.Background(), []Provider{
		{Host: "news1.example.com:563", Factory: factory(0), Connections: 1},
		{Host: "news2.example.com:563", Factory: factory(1), Connections: 1},
	}, WithDispatchStrategy(DispatchFIFO))
	if err != nil {
		t.Fatalf("NewClient() error = %v", err)
	}
	defer func() { _ = c.Close() }()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	first, err := c.Stat(ctx, "id@test")
	if err != nil || first.Provider == "" {
		t.Fatalf("Stat() = %+v, %v", first, err)
	}
	second, err := c.Stat(WithAvoidedProvider(ctx, first.Provider), "id@test")
	if err != nil {
		t.Fatalf("Stat() avoiding %q: %v", first.Provider, err)
	}
	if second.Provider == first.Provider {
		t.Fatalf("avoided provider %q answered again", first.Provider)
	}
	if counts[0].Load()+counts[1].Load() != 2 {
		t.Fatalf("requests = [%d, %d], want one each", counts[0].Load(), counts[1].Load())
	}
}

func TestAvoidedLoneProviderIsStillAsked(t *testing.T) {
	c, err := NewClient(context.Background(), []Provider{{
		Host: "news1.example.com:563", Connections: 1,
		Factory: func(ctx context.Context) (net.Conn, error) {
			client, server := net.Pipe()
			go func() {
				_, _ = server.Write([]byte("200 server ready\r\n"))
				buf := make([]byte, 4096)
				for {
					if _, err := server.Read(buf); err != nil {
						return
					}
					_, _ = server.Write([]byte("223 0 <id@test>\r\n"))
				}
			}()
			return client, nil
		},
	}})
	if err != nil {
		t.Fatalf("NewClient() error = %v", err)
	}
	defer func() { _ = c.Close() }()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	first, err := c.Stat(ctx, "id@test")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := c.Stat(WithAvoidedProvider(ctx, first.Provider), "id@test"); err != nil {
		t.Fatalf("a lone avoided provider must still answer: %v", err)
	}
}
