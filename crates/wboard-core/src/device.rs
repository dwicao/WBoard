//! Device capability -> Whisper model recommendation, ported 1:1 from
//! `DeviceSpecAdvisor.evaluate`. Model identity is carried by its stable
//! string id (the same ids `WhisperModelManager` uses), so this module has
//! no Android types.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ModelVariantId {
    TinyQ51,
    BaseQ51,
    SmallQ51,
    LargeV3TurboQ50,
    LargeV3TurboQ80,
}

impl ModelVariantId {
    pub const fn id(self) -> &'static str {
        match self {
            ModelVariantId::TinyQ51 => "tiny_q5_1",
            ModelVariantId::BaseQ51 => "base_q5_1",
            ModelVariantId::SmallQ51 => "small_q5_1",
            ModelVariantId::LargeV3TurboQ50 => "large_v3_turbo_q5_0",
            ModelVariantId::LargeV3TurboQ80 => "large_v3_turbo_q8_0",
        }
    }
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
