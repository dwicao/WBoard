//! Device capability -> Whisper model recommendation, ported 1:1 from
//! `DeviceSpecAdvisor.evaluate`. Model identity is carried by its stable
//! string id (the same ids `WhisperModelManager` uses), so this module has
//! no Android types.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ModelVariantId {
    TinyQ51,
    BaseQ51,
    SmallQ51,
    MediumIdQ50,
    LargeV3TurboQ50,
    LargeV3TurboQ80,
}

impl ModelVariantId {
    pub const fn id(self) -> &'static str {
        match self {
            ModelVariantId::TinyQ51 => "tiny_q5_1",
            ModelVariantId::BaseQ51 => "base_q5_1",
            ModelVariantId::SmallQ51 => "small_q5_1",
            ModelVariantId::MediumIdQ50 => "medium_id_q5_0",
            ModelVariantId::LargeV3TurboQ50 => "large_v3_turbo_q5_0",
            ModelVariantId::LargeV3TurboQ80 => "large_v3_turbo_q8_0",
        }
    }

    pub const fn meta(self) -> ModelVariantMeta {
        match self {
            ModelVariantId::TinyQ51 => ALL_MODEL_VARIANTS[0],
            ModelVariantId::BaseQ51 => ALL_MODEL_VARIANTS[1],
            ModelVariantId::SmallQ51 => ALL_MODEL_VARIANTS[2],
            ModelVariantId::MediumIdQ50 => ALL_MODEL_VARIANTS[3],
            ModelVariantId::LargeV3TurboQ50 => ALL_MODEL_VARIANTS[4],
            ModelVariantId::LargeV3TurboQ80 => ALL_MODEL_VARIANTS[5],
        }
    }
}

/// Everything the shell needs to download/present a model variant.
/// This table is the single source of truth; the Kotlin
/// `WhisperModelManager.ModelVariant` reads it over JNI (and only
/// falls back to a built-in copy when the Rust library is missing).
/// Entry order matches the `ModelVariantId` declaration order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ModelVariantMeta {
    pub id: ModelVariantId,
    pub tier_label: &'static str,
    pub file_name: &'static str,
    pub display_name: &'static str,
    pub spec_summary: &'static str,
    pub size_bytes: i64,
    pub sha256: &'static str,
}

pub const ALL_MODEL_VARIANTS: [ModelVariantMeta; 6] = [
    ModelVariantMeta {
        id: ModelVariantId::TinyQ51,
        tier_label: "LOW",
        file_name: "ggml-tiny-q5_1.bin",
        display_name: "Whisper Tiny Q5_1 (~31 MB)",
        spec_summary: "Min RAM 3 GB · Paling cepat & ringan, akurasi dasar",
        size_bytes: 32_152_673,
        sha256: "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7",
    },
    ModelVariantMeta {
        id: ModelVariantId::BaseQ51,
        tier_label: "STANDARD",
        file_name: "ggml-base-q5_1.bin",
        display_name: "Whisper Base Q5_1 (~57 MB)",
        spec_summary: "Min RAM 4 GB · Seimbang untuk HP kelas menengah",
        size_bytes: 59_707_625,
        sha256: "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898",
    },
    ModelVariantMeta {
        id: ModelVariantId::SmallQ51,
        tier_label: "OPTIMAL",
        file_name: "ggml-small-q5_1.bin",
        display_name: "Whisper Small Q5_1 (~181 MB)",
        spec_summary: "Min RAM 6 GB (64-bit) · Sweet-spot terbaik: cepat & akurat ID/gaul",
        size_bytes: 190_085_487,
        sha256: "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb",
    },
    ModelVariantMeta {
        id: ModelVariantId::MediumIdQ50,
        tier_label: "ID FORMAL",
        file_name: "ggml-model-medium-id-q5_0.bin",
        display_name: "Whisper Medium ID Q5_0 (~514 MB)",
        spec_summary: "Min RAM 8 GB (64-bit) · Fine-tune Bahasa Indonesia baku (Apache 2.0)",
        size_bytes: 539_212_467,
        sha256: "da09c51f05f78a727d37325e2d1ad7b78c20597593215276e820cd7fa1e92e0f",
    },
    ModelVariantMeta {
        id: ModelVariantId::LargeV3TurboQ50,
        tier_label: "HIGH / TURBO",
        file_name: "ggml-large-v3-turbo-q5_0.bin",
        display_name: "Large-v3 Turbo Q5_0 (~547 MB)",
        spec_summary: "Min RAM 8 GB (64-bit) · Akurasi tinggi kelas Large-v3, decoder cepat",
        size_bytes: 574_041_195,
        sha256: "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
    },
    ModelVariantMeta {
        id: ModelVariantId::LargeV3TurboQ80,
        tier_label: "MAX",
        file_name: "ggml-large-v3-turbo-q8_0.bin",
        display_name: "Large-v3 Turbo Q8_0 (~834 MB)",
        spec_summary: "Min RAM 12 GB (64-bit Flagship) · Akurasi maksimal Bahasa Indonesia & gaul",
        size_bytes: 874_188_075,
        sha256: "317eb69c11673c9de1e1f0d459b253999804ec71ac4c23c17ecf5fbe24e259a1",
    },
];

/// Packed wire format for the JNI shell: variants joined by `\u{1F}`,
/// fields by `\u{1D}`: id, tier, file name, display name, spec
/// summary, size bytes, sha256.
pub fn pack_model_variants() -> String {
    let mut out = String::new();
    for (index, meta) in ALL_MODEL_VARIANTS.iter().enumerate() {
        if index > 0 {
            out.push('\u{1F}');
        }
        out.push_str(meta.id.id());
        out.push('\u{1D}');
        out.push_str(meta.tier_label);
        out.push('\u{1D}');
        out.push_str(meta.file_name);
        out.push('\u{1D}');
        out.push_str(meta.display_name);
        out.push('\u{1D}');
        out.push_str(meta.spec_summary);
        out.push('\u{1D}');
        out.push_str(&meta.size_bytes.to_string());
        out.push('\u{1D}');
        out.push_str(meta.sha256);
    }
    out
}

#[derive(Debug, Clone, PartialEq)]
pub struct SpecReport {
    pub total_ram_gb: f32,
    pub cpu_cores: i32,
    pub is_64_bit: bool,
    pub optimal_model: ModelVariantId,
    pub max_supported_model: ModelVariantId,
}

pub fn evaluate(total_ram_gb: f32, cpu_cores: i32, is_64_bit: bool) -> SpecReport {
    if !is_64_bit || total_ram_gb < 3.5 {
        return SpecReport {
            total_ram_gb,
            cpu_cores,
            is_64_bit,
            optimal_model: ModelVariantId::TinyQ51,
            max_supported_model: ModelVariantId::BaseQ51,
        };
    }
    if total_ram_gb < 5.5 {
        return SpecReport {
            total_ram_gb,
            cpu_cores,
            is_64_bit: true,
            optimal_model: ModelVariantId::BaseQ51,
            max_supported_model: ModelVariantId::SmallQ51,
        };
    }
    if total_ram_gb < 10.5 {
        return SpecReport {
            total_ram_gb,
            cpu_cores,
            is_64_bit: true,
            optimal_model: ModelVariantId::SmallQ51,
            max_supported_model: ModelVariantId::LargeV3TurboQ50,
        };
    }
    // Flagship 11-12+ GB RAM: Small is still optimal for instant daily
    // keyboard latency, while Large-v3 Turbo Q8_0 is supported for maximum
    // Indonesian accuracy.
    SpecReport {
        total_ram_gb,
        cpu_cores,
        is_64_bit: true,
        optimal_model: ModelVariantId::SmallQ51,
        max_supported_model: ModelVariantId::LargeV3TurboQ80,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metadata_table_matches_ids_and_packs_seven_fields() {
        let expected_ids = [
            "tiny_q5_1",
            "base_q5_1",
            "small_q5_1",
            "medium_id_q5_0",
            "large_v3_turbo_q5_0",
            "large_v3_turbo_q8_0",
        ];
        assert_eq!(ALL_MODEL_VARIANTS.len(), expected_ids.len());
        for (meta, expected_id) in ALL_MODEL_VARIANTS.iter().zip(expected_ids) {
            assert_eq!(meta.id.id(), expected_id);
            assert_eq!(meta.id.meta(), *meta);
            assert!(meta.size_bytes > 0);
            assert_eq!(meta.sha256.len(), 64);
            assert!(meta.file_name.starts_with("ggml-"));
        }

        let packed = pack_model_variants();
        let records: Vec<&str> = packed.split('\u{1F}').collect();
        assert_eq!(records.len(), ALL_MODEL_VARIANTS.len());
        for record in &records {
            assert_eq!(record.split('\u{1D}').count(), 7);
        }
        assert!(records[0].starts_with("tiny_q5_1"));
    }

    #[test]
    fn recommends_tiny_on_low_ram_or_32bit() {
        let low = evaluate(3.0, 4, true);
        assert_eq!(low.optimal_model, ModelVariantId::TinyQ51);
        assert_eq!(low.max_supported_model, ModelVariantId::BaseQ51);

        let bit32 = evaluate(6.0, 8, false);
        assert_eq!(bit32.optimal_model, ModelVariantId::TinyQ51);
    }

    #[test]
    fn recommends_base_on_4gb() {
        let mid = evaluate(4.0, 8, true);
        assert_eq!(mid.optimal_model, ModelVariantId::BaseQ51);
        assert_eq!(mid.max_supported_model, ModelVariantId::SmallQ51);
    }

    #[test]
    fn recommends_small_as_optimal_on_6_to_12gb() {
        let six = evaluate(6.0, 8, true);
        assert_eq!(six.optimal_model, ModelVariantId::SmallQ51);
        assert_eq!(six.max_supported_model, ModelVariantId::LargeV3TurboQ50);

        let twelve = evaluate(12.0, 8, true);
        assert_eq!(twelve.optimal_model, ModelVariantId::SmallQ51);
        assert_eq!(twelve.max_supported_model, ModelVariantId::LargeV3TurboQ80);
    }
}
