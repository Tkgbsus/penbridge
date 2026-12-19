//go:build !windows

package main

func setupConsole()             {}
func startedFromExplorer() bool { return false }
