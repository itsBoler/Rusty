//! Project save-folder and read-only asset helpers.
//!
//! The host passes the active project directory via `RUSTY_PROJECT_DIR` (or derives
//! it from `RUSTY_RESULT_PATH` for graphics processes). All relative paths are
//! validated to stay inside their folder and reject `..`, absolute paths and symlinks.

use std::fs;
use std::path::{Component, Path, PathBuf};

/// Active project directory provided by the Rusty host, if available.
pub fn project_dir() -> Option<PathBuf> {
    if let Some(dir) = std::env::var_os("RUSTY_PROJECT_DIR") {
        if !dir.is_empty() {
            return Some(PathBuf::from(dir));
        }
    }
    let result = std::env::var_os("RUSTY_RESULT_PATH")?;
    let result = PathBuf::from(result);
    result.parent().filter(|p| !p.as_os_str().is_empty()).map(Path::to_path_buf)
}

fn validate_relative(name: &str) -> Result<PathBuf, String> {
    if name.trim().is_empty() {
        return Err("path must not be empty".to_string());
    }
    let path = Path::new(name);
    if path.is_absolute() {
        return Err(format!("path must be relative: {name}"));
    }
    let mut out = PathBuf::new();
    for component in path.components() {
        match component {
            Component::Normal(part) => out.push(part),
            Component::CurDir => {}
            _ => return Err(format!("path escapes its folder: {name}")),
        }
    }
    if out.as_os_str().is_empty() {
        return Err(format!("path must name a file: {name}"));
    }
    Ok(out)
}

fn safe_join(base: &Path, name: &str) -> Result<PathBuf, String> {
    let rel = validate_relative(name)?;
    let mut current = base.to_path_buf();
    for component in rel.components() {
        current.push(component);
        if let Ok(meta) = fs::symlink_metadata(&current) {
            if meta.file_type().is_symlink() {
                return Err(format!("symlink paths are not allowed: {name}"));
            }
        }
    }
    Ok(base.join(rel))
}

/// Persistent per-project save directory (`<project>/saves`), created on demand.
pub fn save_dir() -> Result<PathBuf, String> {
    let dir = project_dir()
        .ok_or_else(|| "project directory unavailable (run inside Rusty)".to_string())?
        .join("saves");
    fs::create_dir_all(&dir).map_err(|e| format!("create save folder {}: {e}", dir.display()))?;
    Ok(dir)
}

/// Resolve a safe path inside the save folder (does not create the file).
pub fn save_path(name: &str) -> Result<PathBuf, String> {
    safe_join(&save_dir()?, name)
}

/// Write bytes to a save file atomically, creating parent folders as needed.
pub fn write_save(name: &str, bytes: &[u8]) -> Result<PathBuf, String> {
    let path = save_path(name)?;
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)
            .map_err(|e| format!("create save parent {}: {e}", parent.display()))?;
    }
    let tmp = path.with_extension(format!(
        "{}.tmp",
        path.extension().and_then(|e| e.to_str()).unwrap_or("save")
    ));
    fs::write(&tmp, bytes).map_err(|e| format!("write save {}: {e}", tmp.display()))?;
    fs::rename(&tmp, &path).map_err(|e| format!("finish save {}: {e}", path.display()))?;
    Ok(path)
}

/// Read a save file, returning `Ok(None)` when it does not exist yet.
pub fn read_save(name: &str) -> Result<Option<Vec<u8>>, String> {
    let path = save_path(name)?;
    match fs::read(&path) {
        Ok(bytes) => Ok(Some(bytes)),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(format!("read save {}: {e}", path.display())),
    }
}

/// Project assets directory (`<project>/assets`).
pub fn asset_dir() -> Result<PathBuf, String> {
    let dir = project_dir()
        .ok_or_else(|| "project directory unavailable (run inside Rusty)".to_string())?
        .join("assets");
    Ok(dir)
}

/// Resolve a safe path inside the read-only project assets folder.
pub fn asset_path(name: &str) -> Result<PathBuf, String> {
    safe_join(&asset_dir()?, name)
}

/// Read an asset file from `<project>/assets`.
pub fn read_asset(name: &str) -> Result<Vec<u8>, String> {
    let path = asset_path(name)?;
    fs::read(&path).map_err(|e| format!("read asset {}: {e}", path.display()))
}

/// List asset files recursively as slash-separated relative paths (sorted).
pub fn list_assets() -> Result<Vec<String>, String> {
    let root = asset_dir()?;
    if !root.is_dir() {
        return Ok(Vec::new());
    }
    let mut out = Vec::new();
    collect_assets(&root, &root, &mut out)?;
    out.sort();
    Ok(out)
}

fn collect_assets(root: &Path, dir: &Path, out: &mut Vec<String>) -> Result<(), String> {
    let entries = fs::read_dir(dir).map_err(|e| format!("list assets {}: {e}", dir.display()))?;
    for entry in entries {
        let entry = entry.map_err(|e| format!("list assets {}: {e}", dir.display()))?;
        let meta = entry
            .metadata()
            .map_err(|e| format!("read asset metadata {}: {e}", entry.path().display()))?;
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_dir() {
            collect_assets(root, &entry.path(), out)?;
        } else if meta.is_file() {
            if let Ok(rel) = entry.path().strip_prefix(root) {
                out.push(rel.to_string_lossy().replace('\\', "/"));
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    static ENV_LOCK: Mutex<()> = Mutex::new(());

    #[test]
    fn save_and_asset_helpers_work_and_reject_escapes() {
        let _guard = ENV_LOCK.lock().unwrap();
        let root = std::env::temp_dir().join(format!(
            "rusty-storage-test-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(root.join("assets/sub")).unwrap();
        fs::write(root.join("assets/sub/hello.txt"), b"asset-data").unwrap();
        let old_dir = std::env::var_os("RUSTY_PROJECT_DIR");
        let old_result = std::env::var_os("RUSTY_RESULT_PATH");
        std::env::set_var("RUSTY_PROJECT_DIR", &root);
        std::env::remove_var("RUSTY_RESULT_PATH");

        assert_eq!(save_dir().unwrap(), root.join("saves"));
        let saved = write_save("slot/one.bin", b"hello-save").unwrap();
        assert_eq!(saved, root.join("saves/slot/one.bin"));
        assert_eq!(read_save("slot/one.bin").unwrap(), Some(b"hello-save".to_vec()));
        assert_eq!(read_save("missing.bin").unwrap(), None);
        assert_eq!(read_asset("sub/hello.txt").unwrap(), b"asset-data");
        assert_eq!(list_assets().unwrap(), vec!["sub/hello.txt".to_string()]);
        assert!(save_path("../escape").is_err());
        assert!(save_path("/absolute").is_err());
        assert!(read_asset("../secret").is_err());
        assert!(read_asset("missing.txt").is_err());

        match old_dir {
            Some(v) => std::env::set_var("RUSTY_PROJECT_DIR", v),
            None => std::env::remove_var("RUSTY_PROJECT_DIR"),
        }
        match old_result {
            Some(v) => std::env::set_var("RUSTY_RESULT_PATH", v),
            None => std::env::remove_var("RUSTY_RESULT_PATH"),
        }
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn project_dir_falls_back_to_result_path_parent() {
        let _guard = ENV_LOCK.lock().unwrap();
        let old_dir = std::env::var_os("RUSTY_PROJECT_DIR");
        let old_result = std::env::var_os("RUSTY_RESULT_PATH");
        std::env::remove_var("RUSTY_PROJECT_DIR");
        std::env::set_var("RUSTY_RESULT_PATH", "/tmp/rusty-project/.rusty-graphics-result");
        assert_eq!(project_dir(), Some(PathBuf::from("/tmp/rusty-project")));
        match old_dir {
            Some(v) => std::env::set_var("RUSTY_PROJECT_DIR", v),
            None => std::env::remove_var("RUSTY_PROJECT_DIR"),
        }
        match old_result {
            Some(v) => std::env::set_var("RUSTY_RESULT_PATH", v),
            None => std::env::remove_var("RUSTY_RESULT_PATH"),
        }
    }
}
