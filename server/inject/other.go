//go:build !windows && !linux

package inject

import "fmt"

func New(opts Options) (Injector, error) {
	return nil, fmt.Errorf("this operating system is not supported yet (Windows and Linux are)")
}
