func fsStat(path string) FsStatResult {
  info, err := os.Stat(path)
  if err != nil {
    if os.IsNotExist(err) {
      return FsStatResult{Ok: true, Code: 0, Exists: false}
    }
    return FsStatResult{Ok: false, Code: formosaErrCode(err), Exists: false}
  }
  return FsStatResult{
    Ok: true,
    Code: 0,
    Exists: true,
    IsFile: info.Mode().IsRegular(),
    IsDir: info.IsDir(),
    Size: info.Size(),
  }
}

func fsReadText(path string) FsReadTextResult {
  content, err := os.ReadFile(path)
  if err != nil {
    return FsReadTextResult{Ok: false, Code: formosaErrCode(err)}
  }
  if !utf8.Valid(content) {
    return FsReadTextResult{Ok: false, Code: 1}
  }
  return FsReadTextResult{Ok: true, Code: 0, Content: string(content)}
}

func fsWriteText(path string, content string) FsWriteResult {
  err := os.WriteFile(path, []byte(content), 0644)
  if err != nil {
    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(len([]byte(content)))}
}

func fsAppendText(path string, content string) FsWriteResult {
  file, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0644)
  if err != nil {
    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
  }
  defer file.Close()
  n, err := io.WriteString(file, content)
  if err != nil {
    return FsWriteResult{Ok: false, Code: formosaErrCode(err), BytesWritten: int64(n)}
  }
  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(n)}
}

func fsReadBytes(path string) FsReadBytesResult {
  content, err := os.ReadFile(path)
  if err != nil {
    return FsReadBytesResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsReadBytesResult{Ok: true, Code: 0, Content: content}
}

func fsWriteBytes(path string, content []byte) FsWriteResult {
  err := os.WriteFile(path, content, 0644)
  if err != nil {
    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(len(content))}
}

func fsAppendBytes(path string, content []byte) FsWriteResult {
  file, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0644)
  if err != nil {
    return FsWriteResult{Ok: false, Code: formosaErrCode(err)}
  }
  defer file.Close()
  n, err := file.Write(content)
  if err != nil {
    return FsWriteResult{Ok: false, Code: formosaErrCode(err), BytesWritten: int64(n)}
  }
  return FsWriteResult{Ok: true, Code: 0, BytesWritten: int64(n)}
}

func fsCurrentDir() FsPathResult {
  path, err := os.Getwd()
  if err != nil {
    return FsPathResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsPathResult{Ok: true, Code: 0, Path: path}
}

func fsCreateDir(path string) FsOpResult {
  err := os.Mkdir(path, 0755)
  if err != nil && !os.IsExist(err) {
    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsOpResult{Ok: true, Code: 0}
}

func fsRemoveFile(path string) FsOpResult {
  err := os.Remove(path)
  if err != nil {
    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsOpResult{Ok: true, Code: 0}
}

func fsRemoveDir(path string) FsOpResult {
  err := os.Remove(path)
  if err != nil {
    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsOpResult{Ok: true, Code: 0}
}

func fsRename(from string, to string) FsOpResult {
  err := os.Rename(from, to)
  if err != nil {
    return FsOpResult{Ok: false, Code: formosaErrCode(err)}
  }
  return FsOpResult{Ok: true, Code: 0}
}
