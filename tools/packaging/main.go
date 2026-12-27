// Build the platform containers around the existing Maven JARs.
package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/png"
	"io"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"strings"

	dmg "github.com/jetbrains/go-dmg-writer"
	"github.com/tc-hib/winres"
	"golang.org/x/image/draw"
)

func check(err error) {
	if err != nil {
		panic(err)
	}
}

func read(path string) []byte {
	data, err := os.ReadFile(path)
	check(err)
	return data
}

func write(path string, data []byte, mode os.FileMode) {
	check(os.MkdirAll(filepath.Dir(path), 0755))
	check(os.WriteFile(path, data, mode))
}

func windows(dir, out, jar string, icon image.Image) {
	// Build in a private directory so icon objects cannot be picked up by another build.
	ico, err := winres.NewIconFromResizedImage(icon, []int{16, 24, 32, 48, 64, 128, 256})
	check(err)
	var rs winres.ResourceSet
	check(rs.SetIcon(winres.ID(1), ico))
	var resource bytes.Buffer
	check(rs.WriteObject(&resource, winres.ArchAMD64))
	write(filepath.Join(dir, "icon_windows_amd64.syso"), resource.Bytes(), 0644)
	write(filepath.Join(dir, "main_windows.go"), read("windows/main_windows.go"), 0644)
	write(filepath.Join(dir, "go.mod"), []byte("module io.pclnt/launcher\n"), 0644)
	cmd := exec.Command("go", "build", "-trimpath", "-buildvcs=false", "-ldflags=-s -w -H=windowsgui", "-o", out, ".")
	cmd.Dir = dir
	cmd.Env = append(os.Environ(), "GOOS=windows", "GOARCH=amd64", "CGO_ENABLED=0", "GOWORK=off")
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	check(cmd.Run())
	file, err := os.OpenFile(out, os.O_APPEND|os.O_WRONLY, 0)
	check(err)
	defer file.Close()
	payload, err := os.Open(jar)
	check(err)
	defer payload.Close()
	_, err = io.Copy(file, payload)
	check(err)
}

func icns(icon image.Image) []byte {
	var parts bytes.Buffer
	for _, entry := range []struct {
		kind string
		size int
	}{
		{"icp4", 16}, {"icp5", 32}, {"icp6", 64}, {"ic07", 128}, {"ic08", 256}, {"ic09", 512}, {"ic10", 1024},
	} {
		dst := image.NewNRGBA(image.Rect(0, 0, entry.size, entry.size))
		draw.CatmullRom.Scale(dst, dst.Bounds(), icon, icon.Bounds(), draw.Src, nil)
		var data bytes.Buffer
		check(png.Encode(&data, dst))
		parts.WriteString(entry.kind)
		check(binary.Write(&parts, binary.BigEndian, uint32(data.Len()+8)))
		parts.Write(data.Bytes())
	}
	var file bytes.Buffer
	file.WriteString("icns")
	check(binary.Write(&file, binary.BigEndian, uint32(parts.Len()+8)))
	file.Write(parts.Bytes())
	return file.Bytes()
}

func mac(dir, out, jar, platform, version string, icon image.Image) {
	arch := "x86_64"
	if platform == "macos-arm64" {
		arch = "arm64"
	}
	contents := filepath.Join(dir, "PCL-NT.app", "Contents")
	number, _, _ := strings.Cut(version, "-")
	info := strings.ReplaceAll(string(read("mac/Info.plist")), "@VERSION@", number)
	write(filepath.Join(contents, "Info.plist"), []byte(info), 0644)
	script := strings.ReplaceAll(string(read("mac/launch")), "\r\n", "\n")
	write(filepath.Join(contents, "MacOS", "PCL-NT"), []byte(strings.ReplaceAll(script, "@ARCH@", arch)), 0755)
	write(filepath.Join(contents, "Resources", "PCL-NT.icns"), icns(icon), 0644)
	write(filepath.Join(contents, "Resources", "PCL-NT.jar"), read(jar), 0644)
	volume := dmg.DMG{VolumeName: "PCL-NT", OwnerID: dmg.OwnerIDUnset, GroupID: dmg.OwnerIDUnset}
	// The JAR is already compressed. UDRO also keeps the data-fork and
	// uncompressed sector checksums consistent with this writer.
	check(volume.Create(dir, out, dmg.ModeReadOnly))
}

func build() {
	if len(os.Args) != 6 {
		panic("expected platform, version, JAR, icon and destination")
	}
	platform, version, jar := os.Args[1], os.Args[2], os.Args[3]
	icon, err := png.Decode(bytes.NewReader(read(os.Args[4])))
	check(err)
	dest, err := filepath.Abs(os.Args[5])
	check(err)
	work, err := os.MkdirTemp("", "pclnt-release-")
	check(err)
	defer os.RemoveAll(work)
	staging, err := os.MkdirTemp(filepath.Dir(dest), ".native-")
	check(err)
	defer os.RemoveAll(staging)
	out := filepath.Join(staging, filepath.Base(dest))
	switch platform {
	case "windows-x64":
		windows(work, out, jar, icon)
	case "macos-x64", "macos-arm64":
		mac(work, out, jar, platform, version, icon)
	default:
		panic("unsupported target " + platform)
	}
	check(os.Rename(out, dest))
}

func main() {
	defer func() {
		if err := recover(); err != nil {
			log.Fatal(err)
		}
	}()
	build()
}
