//! Lightweight offline Indonesian & English keyword -> emoji prediction.
//! Pure Rust, zero allocations on lookup.

const EMOJI_MAP: &[(&str, &str)] = &[
    // Greetings, thanks, agreement
    ("makasih", "🙏"),
    ("makasi", "🙏"),
    ("terimakasih", "🙏"),
    ("thanks", "🙏"),
    ("thank", "🙏"),
    ("maaf", "🙏"),
    ("sorry", "😅"),
    ("aamiin", "🤲"),
    ("amin", "🤲"),
    ("doa", "🤲"),
    ("alhamdulillah", "🙏"),
    ("insyaallah", "🤲"),
    ("assalamualaikum", "🙏"),
    ("halo", "👋"),
    ("hai", "👋"),
    ("hello", "👋"),
    ("dadah", "👋"),
    ("bye", "👋"),
    ("oke", "👌"),
    ("ok", "👌"),
    ("okey", "👌"),
    ("siap", "🫡"),
    ("sip", "👍"),
    ("mantap", "🔥"),
    ("mantul", "🔥"),
    ("keren", "🔥"),
    ("gokil", "🔥"),
    ("hebat", "👏"),
    ("selamat", "🎉"),
    ("sukses", "🎉"),
    ("ultah", "🎂"),
    ("selamatnya", "🎉"),
    // Emotions & laughs
    ("wkwk", "😂"),
    ("wkwkwk", "😂"),
    ("haha", "😂"),
    ("hehe", "😄"),
    ("hihi", "🤭"),
    ("ketawa", "😂"),
    ("tertawa", "😂"),
    ("lucu", "😂"),
    ("ngakak", "🤣"),
    ("senang", "😊"),
    ("seneng", "😊"),
    ("bahagia", "😄"),
    ("gembira", "😁"),
    ("senyum", "😊"),
    ("sedih", "😢"),
    ("nangis", "😭"),
    ("menangis", "😭"),
    ("kecewa", "😞"),
    ("marah", "😡"),
    ("kesel", "😤"),
    ("kesal", "😤"),
    ("sebel", "😒"),
    ("kaget", "😱"),
    ("takut", "😨"),
    ("khawatir", "😟"),
    ("bingung", "🤔"),
    ("malu", "😳"),
    ("bangga", "🥹"),
    ("kangen", "🥺"),
    ("rindu", "🥺"),
    ("capek", "😮‍💨"),
    ("cape", "😮‍💨"),
    ("lelah", "😮‍💨"),
    ("ngantuk", "😴"),
    ("tidur", "😴"),
    ("sakit", "🤒"),
    ("demam", "🤒"),
    ("pusing", "🤕"),
    ("batuk", "🤧"),
    ("pilek", "🤧"),
    ("stress", "😫"),
    ("stres", "😫"),
    ("gabut", "🥱"),
    ("mager", "🛋️"),
    ("bosen", "😑"),
    ("bosan", "😑"),
    // Love & relationships
    ("cinta", "❤️"),
    ("sayang", "❤️"),
    ("love", "❤️"),
    ("hati", "❤️"),
    ("peluk", "🤗"),
    ("cium", "😘"),
    ("bucin", "😍"),
    ("cantik", "😍"),
    ("ganteng", "😎"),
    ("nikah", "💍"),
    // Food & drink
    ("makan", "🍽️"),
    ("lapar", "😋"),
    ("laper", "😋"),
    ("enak", "😋"),
    ("lezat", "😋"),
    ("nasi", "🍚"),
    ("mie", "🍜"),
    ("bakso", "🍜"),
    ("soto", "🍲"),
    ("ramen", "🍜"),
    ("sate", "🍢"),
    ("rendang", "🍛"),
    ("ayam", "🍗"),
    ("ikan", "🐟"),
    ("roti", "🍞"),
    ("kue", "🍰"),
    ("kopi", "☕"),
    ("ngopi", "☕"),
    ("coffee", "☕"),
    ("teh", "🍵"),
    ("matcha", "🍵"),
    ("minum", "🥤"),
    ("haus", "🥤"),
    ("pedas", "🌶️"),
    ("pisang", "🍌"),
    ("apel", "🍎"),
    // Places, weather, time, life
    ("hujan", "🌧️"),
    ("gerimis", "🌦️"),
    ("mendung", "☁️"),
    ("panas", "🥵"),
    ("dingin", "🥶"),
    ("petir", "⚡"),
    ("matahari", "☀️"),
    ("pagi", "🌅"),
    ("malam", "🌙"),
    ("rumah", "🏠"),
    ("kantor", "🏢"),
    ("kerja", "💼"),
    ("lembur", "💻"),
    ("laptop", "💻"),
    ("ngoding", "💻"),
    ("coding", "💻"),
    ("belajar", "📚"),
    ("buku", "📚"),
    ("ujian", "📝"),
    ("wisuda", "🎓"),
    ("uang", "💰"),
    ("duit", "💰"),
    ("gaji", "💰"),
    ("bayar", "💳"),
    ("promo", "🏷️"),
    ("hadiah", "🎁"),
    ("mobil", "🚗"),
    ("motor", "🏍️"),
    ("pesawat", "✈️"),
    ("liburan", "🏖️"),
    ("pantai", "🏖️"),
    ("gunung", "⛰️"),
    ("foto", "📷"),
    ("musik", "🎵"),
    ("lagu", "🎵"),
    ("film", "🎬"),
    ("bola", "⚽"),
    ("kucing", "🐱"),
    ("anjing", "🐶"),
    ("bunga", "🌸"),
    ("lebaran", "🌙"),
    ("ramadan", "🌙"),
    ("ramadhan", "🌙"),
    ("mudik", "🚗"),
    ("masjid", "🕌"),
];

pub fn predict_emoji(raw_word: &str) -> &'static str {
    let clean = raw_word.trim().to_lowercase();
    if clean.len() < 2 {
        return "";
    }
    for &(keyword, emoji) in EMOJI_MAP {
        if keyword == clean {
            return emoji;
        }
    }
    ""
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn predicts_expected_indonesian_emojis() {
        assert_eq!(predict_emoji("kopi"), "☕");
        assert_eq!(predict_emoji("MAKASIH"), "🙏");
        assert_eq!(predict_emoji("wkwk"), "😂");
        assert_eq!(predict_emoji("hujan"), "🌧️");
        assert_eq!(predict_emoji("kucing"), "🐱");
        assert_eq!(predict_emoji("tidakada"), "");
        assert_eq!(predict_emoji("a"), "");
    }
}
