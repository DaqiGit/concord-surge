package main

import (
	"context"
	"os"
	"os/signal"
	"syscall"

	"concord-surge/cli/internal/cli"
)

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	os.Exit(cli.New(os.Stdin, os.Stdout, os.Stderr).Run(ctx, os.Args[1:]))
}
