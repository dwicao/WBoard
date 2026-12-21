//! Manual-only updater manifest rules, ported 1:1 from `Updater`:
//! `version.json` parsing (same required/optional fields and defaults) and
//! the APK URL allow-list. HTTP download/streaming stays in the Android
//! shell; only the pure rules live here.

pub const RELEASE_MANIFEST_URL: &str =
    "https://github.com/dwicao/WBoard/releases/latest/download/version.json";
pub const FALLBACK_MANIFEST_URL: &str =
    "https://raw.githubusercontent.com/dwicao/WBoard/main/version.json";
const ALLOWED_APK_PREFIX: &str = "https://github.com/dwicao/WBoard/releases/download/";

pub fn is_safe_apk_url(url: &str) -> bool {
    url.starts_with(ALLOWED_APK_PREFIX) && url.ends_with(".apk")
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Info {
    pub version: String,
    pub version_code: i64,
    pub apk_url: String,
    pub size_bytes: i64,
    pub sha256: String,
    pub released_at: String,
    pub notes: Vec<String>,
}

impl Info {
    pub fn is_newer_than(&self, current_code: i64) -> bool {
        self.version_code > current_code
    }
}

/// Mirrors the Kotlin `JSONObject` reads: `version`, `versionCode`,
/// `apkUrl` are required (throwing when missing/wrong-typed); `sizeBytes`
/// defaults to 0, `sha256`/`releasedAt` to "", and `notes` keeps only
/// non-blank strings.
pub fn parse_manifest(raw_json: &str) -> Result<Info, String> {
    let json: serde_json::Value =
        serde_json::from_str(raw_json).map_err(|e| format!("invalid manifest JSON: {e}"))?;
    let obj = json
        .as_object()
        .ok_or_else(|| "manifest is not a JSON object".to_string())?;

    let required_string = |key: &str| -> Result<String, String> {
        obj.get(key)
            .and_then(|v| v.as_str())
            .map(|s| s.to_string())
            .ok_or_else(|| format!("manifest missing required string field: {key}"))
    };

    let version = required_string("version")?;
    let apk_url = required_string("apkUrl")?;
    let version_code = obj
        .get("versionCode")
        .and_then(|v| v.as_i64())
        .ok_or_else(|| "manifest missing required number field: versionCode".to_string())?;

    let size_bytes = obj
        .get("sizeBytes")
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    let sha256 = obj
        .get("sha256")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let released_at = obj
        .get("releasedAt")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let notes: Vec<String> = obj
        .get("notes")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|item| item.as_str())
                .filter(|s| !s.trim().is_empty())
                .map(|s| s.to_string())
                .collect()
        })
        .unwrap_or_default();

    Ok(Info {
        version,
        version_code,
        apk_url,
        size_bytes,
        sha256,
        released_at,
        notes,
    })
}

/// Packed JNI result: version, versionCode, apkUrl, sizeBytes, sha256,
/// releasedAt, then each note — `\u{1F}`-separated, empty string on parse
/// failure (the shell throws, like the Kotlin `JSONException` path).
pub fn pack_manifest(info: &Info) -> String {
    let mut parts: Vec<String> = vec![
        info.version.clone(),
        info.version_code.to_string(),
        info.apk_url.clone(),
        info.size_bytes.to_string(),
        info.sha256.clone(),
        info.released_at.clone(),
    ];
    parts.extend(info.notes.iter().cloned());
    parts.join("\u{1F}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_version_json_and_compares_version_code() {
        let json = r#"{
              "version": "1.0.2",
              "versionCode": 3,
              "apkUrl": "https://github.com/dwicao/WBoard/releases/download/v1.0.2/WBoard-v1.0.2-release.apk",
              "sizeBytes": 135000,
              "sha256": "abc123",
              "releasedAt": "2026-11-27",
              "notes": ["Fix height", "Add clipboard"]
            }"#;

        let info = parse_manifest(json).unwrap();
        assert_eq!(info.version, "1.0.2");
        assert_eq!(info.version_code, 3);
        assert_eq!(info.size_bytes, 135_000);
        assert_eq!(info.sha256, "abc123");
        assert_eq!(info.notes, vec!["Fix height", "Add clipboard"]);
        assert!(info.is_newer_than(2));
        assert!(!info.is_newer_than(3));
        assert!(is_safe_apk_url(
            "https://github.com/dwicao/WBoard/releases/download/v1.0.2/WBoard-v1.0.2-release.apk"
        ));
        assert!(!is_safe_apk_url("https://evil.example.com/WBoard.apk"));
    }

    #[test]
    fn missing_required_fields_are_errors() {
        assert!(parse_manifest("{}").is_err());
        assert!(parse_manifest(r#"{"version":"1.0.0"}"#).is_err());
        assert!(parse_manifest("bukan json").is_err());
    }

    #[test]
    fn optional_fields_default_and_blank_notes_are_dropped() {
        let info = parse_manifest(
            r#"{"version":"1.0.0","versionCode":1,"apkUrl":"https://x/y.apk","notes":["", "  ", "isi"]}"#,
        )
        .unwrap();
        assert_eq!(info.size_bytes, 0);
        assert_eq!(info.sha256, "");
        assert_eq!(info.released_at, "");
        assert_eq!(info.notes, vec!["isi"]);
    }
}
