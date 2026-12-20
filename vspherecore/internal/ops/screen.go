package ops

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"io"
	"path"
	"reflect"
	"strings"
	"time"

	"github.com/vmware/govmomi/object"
	"github.com/vmware/govmomi/vim25/methods"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/compat"
	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// ScreenshotResult — данные vm.screenshot.
type ScreenshotResult struct {
	MimeType   string `json:"mimeType"`
	DataBase64 string `json:"dataBase64"`
	Width      int    `json:"width"`
	Height     int    `json:"height"`
	SizeBytes  int    `json:"sizeBytes"`
}

// maxScreenshotBytes ограничивает размер скачиваемого скриншота.
const maxScreenshotBytes = 32 << 20

// Screenshot снимает скриншот консоли ВМ через SOAP-метод
// VirtualMachine.CreateScreenshot_Task: задача сохраняет PNG на датасторе
// и возвращает путь к файлу, затем файл скачивается через datastore.Download.
func Screenshot(ctx context.Context, s *session.Session, morID string) (*ScreenshotResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	apiVersion := ""
	if s != nil {
		apiVersion = s.ApiVersion
	}
	if !compat.Supported(apiVersion, "VirtualMachine.CreateScreenshot") {
		return nil, nil, errs.New(errs.CodeUnsupportedVersion,
			"VM screenshot requires ESXi 4.0 or newer (host API "+apiVersion+")",
			"use the Host Client web console on older hosts",
			false,
			map[string]any{"apiVersion": apiVersion})
	}
	if s == nil || s.Vim == nil {
		return nil, nil, errs.New(errs.CodeInternal, "session is not connected", "run session.connect first", false, nil)
	}

	start := time.Now()
	// В govmomi v0.56.2 нет обёртки VirtualMachine.Screenshot, поэтому
	// вызываем SOAP-метод напрямую.
	resp, err := methods.CreateScreenshot_Task(ctx, s.Vim, &types.CreateScreenshot_Task{This: vmRef(id)})
	if err != nil {
		return nil, nil, errs.FromError(err)
	}
	if resp == nil || resp.Returnval.Value == "" {
		return nil, nil, errs.New(errs.CodeInternal,
			"host returned an empty task reference",
			"the host did not return a task from CreateScreenshot_Task",
			false,
			nil)
	}
	t := object.NewTask(s.Vim, resp.Returnval)
	ti, werr := waitScreenshotTask(ctx, t)
	if werr != nil {
		return nil, nil, werr
	}
	if ti.State != types.TaskInfoStateSuccess {
		msg := ""
		if ti.Error != nil {
			msg = ti.Error.LocalizedMessage
			if msg == "" && ti.Error.Fault != nil {
				msg = fmt.Sprintf("%T", ti.Error.Fault)
			}
		}
		if msg == "" {
			msg = "screenshot task failed (state=" + string(ti.State) + ")"
		}
		return nil, nil, errs.New(errs.CodeTaskFailed,
			errs.SanitizeText(msg),
			"check that the VM is powered on, has an active display and the datastore has free space",
			false,
			map[string]any{
				"taskKey":    ti.Key,
				"state":      string(ti.State),
				"durationMs": time.Since(start).Milliseconds(),
			})
	}

	shotPath := screenshotFilePath(ti.Result)
	if shotPath == "" {
		return nil, nil, errs.New(errs.CodeTaskFailed,
			"screenshot task did not return a file path",
			"the host returned an unexpected CreateScreenshot_Task result",
			false,
			map[string]any{"taskKey": ti.Key, "resultType": fmt.Sprintf("%T", ti.Result)})
	}
	dsName, relPath, ok := parseDatastorePath(shotPath)
	if !ok || relPath == "" {
		return nil, nil, errs.New(errs.CodeTaskFailed,
			"screenshot path has an unexpected format: "+shotPath,
			"expected a datastore path like [datastore] vm/vm-1.png",
			false,
			map[string]any{"path": shotPath})
	}
	ds, err := findDatastoreObject(ctx, s, dsName)
	if err != nil {
		return nil, nil, errs.New(errs.CodePropertyNotFound,
			"datastore is not found: "+dsName,
			"check that the datastore holding the VM is accessible",
			false,
			map[string]any{"datastore": dsName})
	}
	rc, _, derr := ds.Download(ctx, relPath, nil)
	if derr != nil {
		if isFileNotFoundErr(derr) {
			return nil, nil, errs.New(errs.CodePropertyNotFound,
				"screenshot file is not found on the datastore",
				"the host may have failed to save the screenshot; check free space on the datastore",
				false,
				map[string]any{"file": relPath, "datastore": dsName})
		}
		return nil, nil, errs.FromError(derr)
	}
	defer rc.Close()

	data, rerr := io.ReadAll(io.LimitReader(rc, maxScreenshotBytes+1))
	if rerr != nil {
		return nil, nil, errs.FromError(rerr)
	}
	if len(data) == 0 {
		return nil, nil, errs.New(errs.CodeTaskFailed,
			"screenshot file is empty",
			"the VM may not have a display or the screenshot was not written",
			false,
			map[string]any{"file": shotPath})
	}
	if len(data) > maxScreenshotBytes {
		return nil, nil, errs.New(errs.CodeTaskFailed,
			fmt.Sprintf("screenshot file is too large (over %d bytes)", maxScreenshotBytes),
			"reduce the VM screen resolution",
			false,
			map[string]any{"file": shotPath, "maxBytes": maxScreenshotBytes})
	}
	width, height := pngDimensions(data)
	return &ScreenshotResult{
		MimeType:   screenshotMimeType(relPath, data),
		DataBase64: base64.StdEncoding.EncodeToString(data),
		Width:      width,
		Height:     height,
		SizeBytes:  len(data),
	}, []string{}, nil
}

// waitScreenshotTask ждёт завершения задачи и возвращает полный TaskInfo.
// В отличие от waitTask, здесь нужен TaskInfo.Result (путь к скриншоту).
// Ошибка самой задачи (state=error) не является ошибкой ожидания:
// TaskInfo возвращается, а состояние проверяет вызывающий код.
func waitScreenshotTask(ctx context.Context, t *object.Task) (*types.TaskInfo, error) {
	type waitOutcome struct {
		info *types.TaskInfo
		err  error
	}
	ch := make(chan waitOutcome, 1)
	go func() {
		ti, err := t.WaitForResultEx(ctx)
		ch <- waitOutcome{info: ti, err: err}
	}()
	select {
	case <-ctx.Done():
		return nil, errs.FromError(ctx.Err())
	case out := <-ch:
		if out.info != nil {
			return out.info, nil
		}
		if ctx.Err() != nil {
			return nil, errs.FromError(ctx.Err())
		}
		if out.err != nil {
			return nil, errs.FromError(out.err)
		}
		return nil, errs.New(errs.CodeInternal,
			"task info is empty",
			"the host did not return TaskInfo for the screenshot task",
			false,
			nil)
	}
}

// screenshotFilePath извлекает путь к файлу скриншота из TaskInfo.Result.
// Хост возвращает строку вида "[datastore] vm/vm-1.png"; на случай
// объектного результата с полем screenShotFile поддерживаем структуры
// и map через reflection.
func screenshotFilePath(v types.AnyType) string {
	if v == nil {
		return ""
	}
	switch x := v.(type) {
	case string:
		return strings.TrimSpace(x)
	case *string:
		if x == nil {
			return ""
		}
		return strings.TrimSpace(*x)
	case []byte:
		return strings.TrimSpace(string(x))
	case map[string]any:
		for _, key := range []string{"screenShotFile", "ScreenShotFile", "screenshotFile"} {
			if s, ok := x[key].(string); ok && strings.TrimSpace(s) != "" {
				return strings.TrimSpace(s)
			}
		}
		return ""
	}
	rv := reflect.ValueOf(v)
	for rv.Kind() == reflect.Ptr || rv.Kind() == reflect.Interface {
		if rv.IsNil() {
			return ""
		}
		rv = rv.Elem()
	}
	if rv.Kind() == reflect.Struct {
		for _, name := range []string{"ScreenShotFile", "ScreenshotFile", "ScreenShotPath"} {
			f := rv.FieldByName(name)
			if f.IsValid() && f.Kind() == reflect.String {
				return strings.TrimSpace(f.String())
			}
		}
	}
	return ""
}

// screenshotMimeType определяет MIME по расширению, а при неизвестном
// расширении — по сигнатуре файла.
func screenshotMimeType(relPath string, data []byte) string {
	switch strings.ToLower(path.Ext(relPath)) {
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".png":
		return "image/png"
	}
	if len(data) >= 3 && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF {
		return "image/jpeg"
	}
	return "image/png"
}

// pngDimensions читает width/height из IHDR PNG; для не-PNG возвращает 0, 0.
func pngDimensions(data []byte) (int, int) {
	if len(data) < 24 || string(data[:8]) != "\x89PNG\r\n\x1a\n" || string(data[12:16]) != "IHDR" {
		return 0, 0
	}
	w := binary.BigEndian.Uint32(data[16:20])
	h := binary.BigEndian.Uint32(data[20:24])
	if w == 0 || h == 0 || w > 65535 || h > 65535 {
		return 0, 0
	}
	return int(w), int(h)
}

// VMLogsResult — данные vm.logs.
type VMLogsResult struct {
	File       string   `json:"file"`
	Lines      []string `json:"lines"`
	TotalBytes int      `json:"totalBytes"`
	Truncated  bool     `json:"truncated"`
}

const maxVMLogLines = 4000

func isFileNotFoundErr(err error) bool {
	if err == nil {
		return false
	}
	low := strings.ToLower(err.Error())
	return strings.Contains(low, "filenotfound") || strings.Contains(low, "file not found") ||
		strings.Contains(low, "not found") || strings.Contains(low, "notfound")
}

// Logs читает последние строки vmware.log из каталога логов ВМ.
func Logs(ctx context.Context, s *session.Session, morID string, lines int) (*VMLogsResult, []string, error) {
	id, err := requireMorID(morID, "VM")
	if err != nil {
		return nil, nil, err
	}
	if lines <= 0 {
		lines = 200
	}
	if lines > 2000 {
		lines = 2000
	}
	vm, err := retrieveVM(ctx, s, id, []string{"config.files"})
	if err != nil {
		return nil, nil, err
	}
	if vm.Config == nil {
		return nil, nil, errs.New(errs.CodePropertyNotFound, "VM configuration is unavailable", "the host did not return VirtualMachine.Config", false, nil)
	}
	logDir := strings.TrimSpace(vm.Config.Files.LogDirectory)
	if logDir == "" {
		vmPath := strings.TrimSpace(vm.Config.Files.VmPathName)
		if vmPath != "" {
			if dsName, rel, ok := parseDatastorePath(vmPath); ok {
				dir := rel
				if i := strings.LastIndex(dir, "/"); i >= 0 {
					dir = dir[:i]
				} else {
					dir = ""
				}
				logDir = "[" + dsName + "] " + dir
			}
		}
	}
	if logDir == "" {
		return nil, nil, errs.New(errs.CodePropertyNotFound,
			"VM log directory is unavailable",
			"the VM configuration does not report files.logDirectory or files.vmPathName",
			false,
			nil)
	}
	dsName, relDir, ok := parseDatastorePath(logDir)
	if !ok {
		return nil, nil, errs.New(errs.CodePropertyNotFound,
			"VM log directory has an unexpected format",
			"the log directory should look like [datastore] vm/",
			false,
			map[string]any{"logDirectory": logDir})
	}
	relDir = strings.Trim(relDir, "/")
	relPath := "vmware.log"
	if relDir != "" {
		relPath = relDir + "/vmware.log"
	}
	ds, err := findDatastoreObject(ctx, s, dsName)
	if err != nil {
		return nil, nil, errs.New(errs.CodePropertyNotFound,
			"datastore is not found: "+dsName,
			"check that the datastore holding the VM is accessible",
			false,
			map[string]any{"datastore": dsName})
	}
	rc, _, derr := ds.Download(ctx, relPath, nil)
	if derr != nil {
		if isFileNotFoundErr(derr) {
			return nil, nil, errs.New(errs.CodePropertyNotFound,
				"vmware.log is not found on the datastore",
				"the VM may not have been powered on yet or the log file was rotated; check the VM directory",
				false,
				map[string]any{"file": relPath, "datastore": dsName})
		}
		return nil, nil, errs.FromError(derr)
	}
	defer rc.Close()

	ring := make([]string, 0, maxVMLogLines)
	totalLines := 0
	totalBytes := 0
	br := bufio.NewReaderSize(rc, 64*1024)
	for {
		line, rerr := br.ReadString('\n')
		if len(line) > 0 {
			totalBytes += len(line)
			totalLines++
			line = strings.TrimRight(line, "\r\n")
			if len(ring) < maxVMLogLines {
				ring = append(ring, line)
			} else {
				copy(ring, ring[1:])
				ring[len(ring)-1] = line
			}
		}
		if rerr == io.EOF {
			break
		}
		if rerr != nil {
			return nil, nil, errs.FromError(rerr)
		}
	}
	if lines < len(ring) {
		ring = ring[len(ring)-lines:]
	}
	out := make([]string, len(ring))
	copy(out, ring)
	return &VMLogsResult{
		File:       fmt.Sprintf("[%s] %s", dsName, relPath),
		Lines:      out,
		TotalBytes: totalBytes,
		Truncated:  totalLines > maxVMLogLines,
	}, []string{}, nil
}
