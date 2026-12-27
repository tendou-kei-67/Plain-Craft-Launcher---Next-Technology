// Package main is the GUI entry point of the Windows release.
// The shaded JAR follows the PE image, so Java can read it directly without extraction.
package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"unsafe"
)

func compatible(java string) bool {
	path, err := filepath.EvalSymlinks(java)
	if err != nil || !filepath.IsAbs(path) {
		return false
	}
	release, err := os.ReadFile(filepath.Join(filepath.Dir(path), "..", "release"))
	if err != nil {
		return false
	}
	fields := make(map[string]string)
	for _, line := range strings.Split(string(release), "\n") {
		key, value, _ := strings.Cut(line, "=")
		fields[key] = strings.Trim(strings.TrimSpace(value), "\"")
	}
	major, _, _ := strings.Cut(fields["JAVA_VERSION"], ".")
	version, _ := strconv.Atoi(major)
	return version >= 21 && (fields["OS_ARCH"] == "x86_64" || fields["OS_ARCH"] == "amd64")
}

func main() {
	self, err := os.Executable()
	if err != nil {
		fail("无法定位 PCL-NT。")
	}
	var candidates []string
	if home := os.Getenv("JAVA_HOME"); home != "" && filepath.IsAbs(home) {
		if strings.EqualFold(filepath.Base(home), "bin") {
			home = filepath.Dir(home)
		}
		candidates = append(candidates, filepath.Join(home, "bin", "javaw.exe"))
	}
	for _, dir := range filepath.SplitList(os.Getenv("PATH")) {
		if filepath.IsAbs(dir) {
			candidates = append(candidates, filepath.Join(dir, "javaw.exe"))
		}
	}
	if programs := os.Getenv("ProgramFiles"); filepath.IsAbs(programs) {
		for _, vendor := range []string{"Java", "Eclipse Adoptium", "Microsoft", "BellSoft", "Amazon Corretto"} {
			matches, _ := filepath.Glob(filepath.Join(programs, vendor, "*", "bin", "javaw.exe"))
			candidates = append(candidates, matches...)
		}
	}
	for _, java := range candidates {
		if !compatible(java) {
			continue
		}
		cmd := exec.Command(java, append([]string{"-jar", self}, os.Args[1:]...)...)
		cmd.Dir = filepath.Dir(self)
		if cmd.Start() == nil {
			return
		}
	}
	fail("未找到 Java。请安装 64 位 Java 21 或更高版本，并设置 JAVA_HOME 或 PATH。")
}

func fail(message string) {
	title, _ := syscall.UTF16PtrFromString("PCL-NT")
	text, _ := syscall.UTF16PtrFromString(message)
	syscall.NewLazyDLL("user32.dll").NewProc("MessageBoxW").Call(0, uintptr(unsafe.Pointer(text)), uintptr(unsafe.Pointer(title)), 0x10)
	os.Exit(1)
}
