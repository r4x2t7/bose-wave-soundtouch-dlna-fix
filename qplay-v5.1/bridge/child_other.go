//go:build !linux

package main

import "os/exec"

func stopWithParent(c *exec.Cmd) {}
