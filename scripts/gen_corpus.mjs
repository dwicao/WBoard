// Corpus expansion generator (Step 2 of the coverage/accuracy plan).
//
// Builds a sentence bank from curated Indonesian templates + collocation
// lists (every content word is filtered against the shipped unigram
// lexicon), instantiates sentences with a seeded sampler biased toward
// earlier list entries, counts bigrams/trigrams, and merges them into
// id_bigrams.tsv / id_trigrams.tsv below the existing hand-scored rows
// (hand rows keep their 800-970 scores and win their contexts; generated
// rows fill new contexts and deeper ranks, capped top-10 per context —
// the engine only ever reads the top 10 anyway).
//
// The held-out eval sentences in crates/wboard-core/tests/ are NOT used
// here and must stay out of the templates below.
//
// Run: node scripts/gen_corpus.mjs   (rewrites the two TSVs in place)

import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const dictDir = join(root, 'app/src/main/assets/dict');

// --- deterministic sampler -------------------------------------------------
function mulberry32(seed) {
  return function () {
    seed |= 0; seed = (seed + 0x6D2B79F5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const rand = mulberry32(20261221);
// Front-biased pick: earlier entries are the more common collocations.
const pick = (arr) => arr[Math.floor(Math.pow(rand(), 1.4) * arr.length)] ?? arr[0];
const pick2 = (arr) => arr[Math.floor(rand() * arr.length)] ?? arr[0];

// --- lexicon filter ---------------------------------------------------------
const lexicon = new Set();
for (const line of readFileSync(join(dictDir, 'id_unigrams.tsv'), 'utf8').split('\n')) {
  const w = line.split('\t')[0]?.trim().toLowerCase();
  if (w) lexicon.add(w);
}
const known = (w) => lexicon.has(w);
const filt = (arr) => arr.filter(known);

// --- curated vocabulary -----------------------------------------------------
const SUBJ = filt(['saya', 'aku', 'dia', 'kami', 'kita', 'mereka', 'kamu', 'ibu', 'ayah', 'kakak', 'adik', 'nenek', 'kakek', 'guru', 'teman', 'bapak', 'suami', 'istri', 'anak', 'bos', 'dokter', 'tetangga']);
const MODAL = filt(['sudah', 'belum', 'sedang', 'akan', 'mau', 'ingin', 'bisa', 'tidak', 'pernah', 'selalu', 'sering', 'jarang', 'masih', 'lagi']);
const PLACE = filt(['rumah', 'sekolah', 'kantor', 'pasar', 'jakarta', 'bandung', 'bogor', 'surabaya', 'medan', 'semarang', 'bali', 'gedung', 'toko', 'warung', 'kantin', 'kampus', 'terminal', 'stasiun', 'bandara', 'pelabuhan', 'desa', 'kota', 'kampung', 'gunung', 'pantai', 'sungai', 'danau', 'hutan', 'taman', 'lapangan', 'perpustakaan', 'museum', 'bengkel', 'apotek', 'klinik', 'puskesmas', 'gudang', 'garasi', 'dapur', 'kamar', 'halaman', 'jalan', 'jembatan', 'masjid', 'gereja', 'pantai', 'pulau', 'negara', 'negeri', 'ibukota']);
const TIME = filt(['besok pagi', 'besok siang', 'besok sore', 'besok malam', 'besok', 'kemarin pagi', 'kemarin siang', 'kemarin sore', 'kemarin malam', 'kemarin', 'hari ini', 'malam ini', 'pagi ini', 'siang ini', 'sore ini', 'nanti malam', 'nanti siang', 'nanti pagi', 'tadi pagi', 'tadi siang', 'tadi sore', 'tadi malam', 'minggu depan', 'tahun depan', 'bulan depan', 'minggu lalu', 'bulan lalu', 'tahun lalu', 'sekarang', 'nanti', 'setiap hari', 'setiap pagi', 'setiap malam', 'setiap minggu', 'setiap bulan', 'jam tujuh', 'jam delapan', 'jam sembilan']);
const NOUN = filt(['nasi', 'kopi', 'teh', 'air', 'buku', 'surat', 'pesan', 'uang', 'makanan', 'minuman', 'pakaian', 'sepatu', 'tas', 'kunci', 'payung', 'hp', 'telepon', 'mobil', 'motor', 'sepeda', 'rumah', 'pintu', 'jendela', 'meja', 'kursi', 'lampu', 'kamar', 'foto', 'hadiah', 'kue', 'buah', 'sayur', 'beras', 'sate', 'rendang', 'mie', 'telur', 'ayam', 'ikan', 'daging', 'roti', 'susu', 'gula', 'garam', 'tiket', 'dokumen', 'laporan', 'berita', 'kabar', 'waktu', 'jam', 'hari', 'pagi', 'siang', 'sore', 'malam', 'kerja', 'tugas', 'soal', 'ujian', 'hasil', 'harga', 'nama', 'alamat', 'nomor', 'orang', 'anak', 'teman', 'keluarga', 'tetangga', 'guru', 'murid', 'klien', 'pelanggan', 'penjual', 'pembeli', 'sopir', 'petani', 'nelayan', 'bunga', 'pohon', 'kucing', 'anjing', 'burung', 'hujan', 'matahari', 'angin', 'jalan', 'jembatan', 'sungai', 'laut', 'gunung', 'hutan', 'kota', 'desa', 'pasar', 'toko', 'warung', 'sekolah', 'kantor', 'kantin', 'gedung', 'ruang', 'lantai', 'atap', 'dinding', 'tangga', 'kamar mandi']);
const ADJ = filt(['baru', 'baru', 'besar', 'kecil', 'tinggi', 'rendah', 'panjang', 'pendek', 'murah', 'mahal', 'enak', 'lezat', 'panas', 'dingin', 'hangat', 'sejuk', 'ramai', 'sepi', 'bersih', 'kotor', 'rapi', 'baik', 'bagus', 'cantik', 'indah', 'jelek', 'cepat', 'lambat', 'mudah', 'sulit', 'penting', 'aman', 'nyaman', 'senang', 'sedih', 'marah', 'capek', 'lelah', 'ngantuk', 'lapar', 'haus', 'sehat', 'sakit', 'kuat', 'lemah', 'berani', 'malu', 'bangga', 'puas', 'kecewa', 'khawatir', 'tenang', 'gelisah', 'pintar', 'bodoh', 'rajin', 'malas', 'hemat', 'boros', 'jujur', 'sombong', 'ramah', 'kasar', 'halus', 'lembut', 'keras', 'lunak', 'tajam', 'tumpul', 'berat', 'ringan', 'penuh', 'kosong', 'terbuka', 'tertutup', 'aman', 'berbahaya', 'penting', 'biasa', 'aneh', 'lucu', 'serius', 'santai', 'resmi', 'modern', 'kuno', 'lama', 'tua', 'muda']);
// verb -> plausible objects (curated collocations; order = commonness)
const VERB_OBJ = {
  makan: ['nasi', 'sate', 'rendang', 'ayam', 'mie', 'roti', 'kue', 'buah'],
  minum: ['kopi', 'teh', 'air', 'susu', 'jus'],
  beli: ['beras', 'buku', 'tiket', 'sepatu', 'tas', 'kue', 'sayur', 'buah', 'kopi', 'obat', 'pakaian'],
  baca: ['buku', 'koran', 'berita', 'surat', 'pesan', 'dokumen', 'laporan'],
  tulis: ['surat', 'pesan', 'laporan', 'nama', 'alamat', 'catatan', 'tugas', 'soal'],
  kirim: ['pesan', 'surat', 'uang', 'dokumen', 'paket', 'foto', 'laporan'],
  lihat: ['film', 'berita', 'foto', 'pemandangan', 'rumah', 'bunga'],
  buat: ['kue', 'teh', 'kopi', 'surat', 'tugas', 'rumah'],
  masak: ['rendang', 'nasi', 'sayur', 'ayam', 'ikan', 'telur', 'mie'],
  ambil: ['buku', 'payung', 'kunci', 'tas', 'uang', 'dokumen', 'foto'],
  simpan: ['uang', 'dokumen', 'foto', 'buku', 'surat', 'kue'],
  cari: ['kerja', 'rumah', 'uang', 'buku', 'kunci', 'teman', 'informasi'],
  pakai: ['sepatu', 'pakaian', 'tas', 'payung', 'kacamata', 'topi'],
  bawa: ['tas', 'payung', 'buku', 'uang', 'bekal', 'dokumen', 'kunci'],
  jual: ['kue', 'buah', 'sayur', 'beras', 'buku', 'pakaian', 'kopi'],
  antar: ['pesan', 'surat', 'paket', 'dokumen', 'uang'],
  jemput: ['adik', 'kakak', 'ibu', 'ayah', 'teman', 'anak'],
  telepon: ['ibu', 'ayah', 'kakak', 'teman', 'kantor'],
  tanya: ['guru', 'teman', 'tetangga', 'penjual', 'orang'],
  jawab: ['soal', 'pertanyaan', 'pesan', 'surat'],
  bilang: ['ibu', 'ayah', 'teman', 'kakak', 'guru'],
  kerjakan: ['tugas', 'soal', 'laporan', 'pekerjaan'],
  selesaikan: ['tugas', 'soal', 'pekerjaan', 'laporan'],
  mulai: ['kerja', 'belajar', 'makan', 'perjalanan', 'rapat'],
  tunggu: ['bus', 'kereta', 'teman', 'ibu', 'ayah', 'pesanan'],
  pesan: ['kopi', 'teh', 'makanan', 'tiket', 'nasi', 'mie'],
  bayar: ['uang', 'harga', 'tagihan', 'tiket', 'sewa'],
  cuci: ['pakaian', 'piring', 'motor', 'mobil', 'sayur', 'beras'],
  bersihkan: ['kamar', 'rumah', 'dapur', 'meja', 'lantai', 'halaman'],
  perbaiki: ['motor', 'sepeda', 'atap', 'pintu', 'jendela', 'mesin'],
  kunci: ['pintu', 'gerbang', 'rumah', 'kamar', 'tas'],
  buka: ['pintu', 'jendela', 'buku', 'warung', 'toko', 'kantor'],
  tutup: ['pintu', 'jendela', 'warung', 'toko', 'buku'],
  naik: ['bus', 'kereta', 'motor', 'mobil', 'tangga', 'kapal', 'pesawat'],
  turun: ['bus', 'kereta', 'motor', 'mobil', 'tangga'],
  duduk: ['kursi', 'lantai', 'meja'],
  berdiri: ['pintu', 'jendela', 'taman'],
  jalan: ['kaki', 'rumah', 'pasar', 'sekolah'],
  lari: ['lapangan', 'taman', 'rumah'],
  tidur: ['kamar', 'kasur', 'rumah'],
  bangun: ['pagi', 'rumah', 'kamar'],
  mandi: ['kamar mandi', 'air', 'sungai'],
  belajar: ['matematika', 'bahasa', 'pelajaran', 'soal', 'ujian'],
  mengajar: ['murid', 'anak', 'bahasa', 'matematika'],
  bekerja: ['kantor', 'rumah', 'sekolah', 'toko'],
  berangkat: ['pagi', 'rumah', 'kantor', 'sekolah'],
  pulang: ['rumah', 'kampung', 'kantor', 'sekolah'],
  datang: ['rumah', 'kantor', 'sekolah', 'pesta'],
  pergi: ['pasar', 'sekolah', 'kantor', 'jakarta', 'bali', 'rumah'],
  sampai: ['rumah', 'sekolah', 'kantor', 'jakarta', 'tujuan'],
  tiba: ['rumah', 'sekolah', 'kantor', 'stasiun'],
  kembali: ['rumah', 'kampung', 'kantor', 'sekolah'],
  tinggal: ['rumah', 'jakarta', 'desa', 'kota'],
  lahir: ['jakarta', 'bandung', 'surabaya', 'medan', 'rumah'],
  mati: ['rumah', 'kampung'],
  hidup: ['rumah', 'jakarta', 'desa'],
  menang: ['pertandingan', 'lomba', 'ujian', 'permainan'],
  kalah: ['pertandingan', 'lomba', 'ujian', 'permainan'],
  suka: ['kopi', 'teh', 'musik', 'film', 'buku'],
  cinta: ['kamu', 'dia', 'keluarga', 'indonesia'],
  sayang: ['kamu', 'dia', 'ibu', 'ayah', 'keluarga', 'anak'],
  rindu: ['rumah', 'kampung', 'ibu', 'keluarga'],
  khawatir: ['nilai', 'ujian', 'kesehatan', 'harga'],
  berharap: ['hasil', 'ujian', 'kerja', 'kesehatan'],
  butuh: ['uang', 'bantuan', 'waktu', 'istirahat', 'makanan'],
  perlu: ['uang', 'bantuan', 'waktu', 'tiket', 'dokumen'],
  bisa: ['kerja', 'belajar', 'makan', 'pergi', 'pulang'],
  mampu: ['kerja', 'belajar', 'bayar', 'beli'],
  mau: ['makan', 'minum', 'pergi', 'pulang', 'tidur', 'belajar'],
  ingin: ['makan', 'minum', 'pergi', 'pulang', 'beli', 'belajar'],
  harus: ['kerja', 'belajar', 'pergi', 'pulang', 'makan'],
  jangan: ['pergi', 'tidur', 'makan', 'keluar', 'berisik'],
  lupa: ['bawa', 'kirim', 'bayar', 'kunci', 'pesan'],
  ingat: ['pesan', 'janji', 'tanggal', 'nama', 'alamat'],
  tahu: ['berita', 'kabar', 'jalan', 'rumah', 'harga'],
  pikir: ['berita', 'hasil', 'rencana', 'masa depan'],
  rasa: ['lapar', 'haus', 'ngantuk', 'capek', 'senang', 'sedih'],
  terima: ['kasih', 'uang', 'hadiah', 'pesan', 'surat', ' undangan'.trim()],
  dapat: ['hadiah', 'uang', 'nilai', 'kabar', 'tiket'],
  beri: ['uang', 'hadiah', 'pesan', 'buku', 'kue'],
  kasih: ['uang', 'hadiah', 'buku', 'kue', 'pesan'],
  minta: ['uang', 'bantuan', 'izin', 'tolong', 'maaf'],
  tolong: ['ambilkan', 'belikan', 'carikan', 'bukakan', 'tutupkan'],
  bantu: ['kerja', 'belajar', 'masak', 'bersihkan', 'pindahkan'],
  ajak: ['teman', 'kakak', 'adik', 'ibu', 'ayah'],
  undang: ['teman', 'keluarga', 'tetangga', 'guru'],
  kenal: ['orang', 'teman', 'guru', 'nama'],
  temui: ['teman', 'guru', 'dokter', 'klien'],
  kunjungi: ['nenek', 'kakek', 'teman', 'keluarga', 'museum'],
  jaga: ['rumah', 'anak', 'toko', 'hewan'],
  rawat: ['bunga', 'kucing', 'anjing', 'tanaman'],
  tanam: ['pohon', 'bunga', 'sayur', 'padi'],
  siram: ['bunga', 'pohon', 'tanaman'],
  panen: ['padi', 'buah', 'sayur'],
  masaklah: ['nasi'],
};
const VERBS = Object.keys(VERB_OBJ).filter(known);
for (const v of VERBS) VERB_OBJ[v] = filt(VERB_OBJ[v].map((s) => s.trim()));
const VERB_KE = filt(['pergi', 'berangkat', 'pulang', 'kembali', 'datang', 'tiba', 'sampai', 'jalan', 'lari', 'pindah']);
const USED_PLACE = filt(VERB_KE.concat(['sekolah', 'kerja', 'tinggal', 'lahir', 'hidup']));
// Adj+noun direct collocations (no "yang"): curated plausible pairs.
const ADJ_NOUN = [
  ['rumah', 'baru'], ['rumah', 'besar'], ['rumah', 'kecil'], ['rumah', 'tua'], ['rumah', 'sewa'],
  ['mobil', 'baru'], ['mobil', 'merah'], ['mobil', 'bekas'], ['motor', 'baru'], ['motor', 'bekas'],
  ['kopi', 'panas'], ['kopi', 'enak'], ['teh', 'hangat'], ['air', 'dingin'], ['air', 'bersih'],
  ['nasi', 'enak'], ['kue', 'enak'], ['buah', 'segar'], ['sayur', 'segar'], ['ikan', 'segar'],
  ['harga', 'murah'], ['harga', 'mahal'], ['harga', 'tinggi'], ['harga', 'rendah'], ['harga', 'baru'],
  ['jalan', 'ramai'], ['jalan', 'sepi'], ['pasar', 'ramai'], ['sekolah', 'baru'], ['kantor', 'baru'],
  ['hari', 'ini'], ['hari', 'besok'], ['hari', 'kemarin'], ['waktu', 'luang'], ['waktu', 'istirahat'],
  ['orang', 'baik'], ['orang', 'tua'], ['anak', 'baik'], ['anak', 'pintar'], ['teman', 'baik'],
  ['cuaca', 'panas'], ['cuaca', 'dingin'], ['cuaca', 'cerah'], ['hujan', 'deras'], ['hujan', 'kecil'],
  ['angin', 'kencang'], ['matahari', 'panas'], ['api', 'besar'], ['api', 'kecil'],
  ['buku', 'baru'], ['buku', 'lama'], ['buku', 'bagus'], ['surat', 'penting'], ['pesan', 'penting'],
  ['kerja', 'baru'], ['kerja', 'keras'], ['uang', 'banyak'], ['uang', 'sedikit'], ['uang', 'cukup'],
  ['nama', 'baru'], ['tempat', 'baru'], ['tempat', 'lama'], ['guru', 'baik'], ['dokter', 'baik'],
  ['makanan', 'enak'], ['minuman', 'dingin'], ['pakaian', 'baru'], ['sepatu', 'baru'],
  ['kamar', 'bersih'], ['kamar', 'kotor'], ['dapur', 'bersih'], ['halaman', 'luas'],
  ['kota', 'besar'], ['desa', 'kecil'], ['gunung', 'tinggi'], ['sungai', 'besar'], ['laut', 'luas'],
  ['pantai', 'indah'], ['hutan', 'lebat'], ['taman', 'indah'], ['gedung', 'tinggi'],
  ['tiket', 'murah'], ['tiket', 'mahal'], ['dokumen', 'penting'], ['laporan', 'baru'],
  ['berita', 'baru'], ['kabar', 'baik'], ['kabar', 'buruk'], ['hasil', 'bagus'], ['hasil', 'buruk'],
].filter(([n, a]) => known(n) && known(a));
const FIXED = [
  'selamat pagi', 'selamat siang', 'selamat sore', 'selamat malam', 'selamat datang',
  'terima kasih banyak', 'terima kasih atas bantuannya', 'sama sama', 'hati hati di jalan',
  'sampai jumpa lagi', 'sampai jumpa besok', 'kabar baik', 'gimana kabar', 'apa kabar',
  'mohon maaf lahir dan batin', 'semoga sehat selalu', 'semoga berhasil', 'semoga sukses',
  'insyaallah bisa', 'alhamdulillah sehat', 'assalamualaikum wr wb', 'waalaikumsalam',
  'udah makan belum', 'sudah makan belum', 'lagi apa', 'lagi dimana', 'mau kemana',
  'mau makan apa', 'mau minum apa', 'bisa ga', 'bisa nggak', 'gapapa santai aja',
  'engga apa apa', 'nggak apa apa', 'bentar lagi sampe', 'tunggu sebentar ya',
  'hati hati ya', 'jangan lupa ya', 'ingat ya', 'iya nanti aja', 'nanti aja ya',
  'besok aja ya', 'hari ini juga', 'minggu depan aja', 'tahun depan ya',
  'saya mau pergi', 'aku mau pulang', 'saya sudah makan', 'aku belum makan',
  'kamu sudah makan', 'dia belum pulang', 'kami sudah sampai', 'kita berangkat sekarang',
]
  .map((s) => s.split(' ').filter(known).join(' '))
  .filter((s) => s.split(' ').length >= 2);

// --- sentence instantiation ---------------------------------------------------
function sentence() {
  const kind = rand();
  const subj = pick(SUBJ);
  const verb = pick(VERBS);
  const objs = VERB_OBJ[verb];
  const obj = objs.length ? pick(objs) : '';
  const modal = pick(MODAL);
  if (kind < 0.16 && obj) return `${subj} ${modal} ${verb} ${obj}`;
  if (kind < 0.28) return `${subj} ${pick(VERB_KE)} ke ${pick(PLACE)}`;
  if (kind < 0.38 && obj) return `${pick(TIME)} ${subj} ${verb} ${obj}`;
  if (kind < 0.46) return `${pick(TIME)} ${subj} ${pick(VERB_KE)} ke ${pick(PLACE)}`;
  if (kind < 0.54 && obj) return `${subj} ${verb} ${obj} ${pick(TIME)}`;
  if (kind < 0.60 && obj) return `${subj} ${verb} ${obj} untuk ${pick(NOUN)}`;
  if (kind < 0.66 && obj) return `${subj} ${verb} ${obj} di ${pick(PLACE)}`;
  if (kind < 0.72) {
    const [n, a] = pick2(ADJ_NOUN);
    return `${subj} ${pick(MODAL)} lihat ${n} yang ${a}`;
  }
  if (kind < 0.78) return `${pick(NOUN)} yang ${pick(ADJ)} itu ${pick(['bagus', 'enak', 'besar', 'kecil', 'baru', 'lama', 'murah', 'mahal'])}`;
  if (kind < 0.84 && obj) return `setelah ${verb} ${obj} ${subj} ${pick(MODAL)} ${pick(['pergi', 'pulang', 'tidur', 'istirahat'])}`;
  if (kind < 0.90) return `kalau ${subj} ${pick(MODAL)} ${pick(VERBS)} nanti ${pick(['tolong', 'jangan', 'mohon'])} bilang ya`;
  if (kind < 0.95) return pick(FIXED);
  return `${subj} ${pick(['sangat', 'lebih', 'sudah', 'belum', 'masih', 'tidak'])} ${pick(ADJ)}`;
}
const SENTENCES = 9000;
const bigramCounts = new Map(); // "w1\tw2" -> n
const trigramCounts = new Map(); // "w1\tw2\tw3" -> n
const bump = (map, key) => map.set(key, (map.get(key) ?? 0) + 1);
const countSentence = (s) => {
  const toks = s.split(' ').filter(known);
  for (let j = 0; j + 1 < toks.length; j++) bump(bigramCounts, `${toks[j]}\t${toks[j + 1]}`);
  for (let j = 0; j + 2 < toks.length; j++) bump(trigramCounts, `${toks[j]}\t${toks[j + 1]}\t${toks[j + 2]}`);
};
for (let i = 0; i < SENTENCES; i++) countSentence(sentence());

// Noun/adjective-context families: puts every common noun and adjective in
// context position (followed by possessives, prepositions, itu/ini, yang,
// sangat/sekali), which is where next-word coverage was thinnest.
function nounSentence() {
  const kind = rand();
  const noun = pick(NOUN);
  if (kind < 0.16) return `${noun} itu ${pick(ADJ)}`;
  if (kind < 0.28) return `${noun} ini ${pick(ADJ)}`;
  if (kind < 0.40) return `${noun} di ${pick(PLACE)} itu ${pick(ADJ)}`;
  if (kind < 0.50) return `${noun} untuk ${pick(['saya', 'kamu', 'dia', 'kami', 'anak', 'ibu', 'ayah'])}`;
  if (kind < 0.60) return `${noun} dengan ${pick(NOUN)}`;
  if (kind < 0.70) return `${noun} ke ${pick(PLACE)}`;
  if (kind < 0.78) return `${noun} dari ${pick(PLACE)}`;
  if (kind < 0.84) return `${noun} yang ${pick(ADJ)} itu ${pick(['bagus', 'enak', 'murah', 'mahal', 'baru', 'lama'])}`;
  if (kind < 0.90) return `${pick(PLACE)} itu ${pick(ADJ)} sekali`;
  if (kind < 0.95) return `${pick(SUBJ)} ${pick(['sangat', 'lebih', 'paling'])} ${pick(ADJ)}`;
  return `${pick(ADJ)} sekali ${pick(NOUN)} itu`;
}
for (let i = 0; i < 6000; i++) countSentence(nounSentence());

// --- merge with existing hand-scored rows ------------------------------------
function parseTsv(path, cols) {
  const rows = new Map(); // key -> Map(follower -> score)
  for (const line of readFileSync(path, 'utf8').split('\n')) {
    const t = line.trim();
    if (!t || t.startsWith('#')) continue;
    const p = t.split('\t');
    if (p.length < cols + 1) continue;
    const key = p.slice(0, cols).join('\t');
    const fol = p[cols];
    const score = parseInt(p[cols + 1], 10);
    if (!key || !fol || !Number.isFinite(score)) continue;
    if (!rows.has(key)) rows.set(key, new Map());
    rows.get(key).set(fol, Math.max(rows.get(key).get(fol) ?? 0, score));
  }
  return rows;
}
function generatedScores(counts, cols, lo, hi) {
  // Group by context; scale counts per-context into lo..hi. Bigrams use
  // 150..800 (below hand rows 800..970). Trigrams use 150..300: the
  // engine multiplies trigram scores by TRIGRAM_BOOST (3), so generated
  // trigrams top out at 900 — below hand bigrams — and cannot displace
  // hand-authored followers in the top-3 (measured regression v1).
  const byCtx = new Map();
  for (const [key, n] of counts) {
    const p = key.split('\t');
    const ctx = p.slice(0, cols).join('\t');
    const fol = p[cols];
    if (!byCtx.has(ctx)) byCtx.set(ctx, []);
    byCtx.get(ctx).push([fol, n]);
  }
  const out = new Map();
  for (const [ctx, list] of byCtx) {
    const max = Math.max(...list.map(([, n]) => n));
    if (!out.has(ctx)) out.set(ctx, new Map());
    for (const [fol, n] of list) {
      const score = lo + Math.round((hi - lo) * (n / max));
      out.get(ctx).set(fol, Math.max(out.get(ctx).get(fol) ?? 0, score));
    }
  }
  return out;
}
function mergeWrite(fileName, header, cols, genMap) {
  const path = join(dictDir, fileName);
  const merged = parseTsv(path, cols);
  for (const [ctx, fols] of genMap) {
    if (!merged.has(ctx)) merged.set(ctx, new Map());
    for (const [fol, score] of fols) {
      merged.get(ctx).set(fol, Math.max(merged.get(ctx).get(fol) ?? 0, score));
    }
  }
  const lines = [header];
  let ctxCount = 0;
  for (const ctx of [...merged.keys()].sort()) {
    const fols = [...merged.get(ctx).entries()]
      .filter(([, s]) => s > 0)
      .sort((a, b) => b[1] - a[1] || (a[0] < b[0] ? -1 : 1))
      .slice(0, 10);
    if (!fols.length) continue;
    ctxCount++;
    for (const [fol, score] of fols) lines.push(`${ctx}\t${fol}\t${score}`);
  }
  writeFileSync(path, lines.join('\n') + '\n');
  return ctxCount;
}

const bigramCtx = mergeWrite(
  'id_bigrams.tsv',
  '# Bigram konteks kata berikutnya. Hanya 10 pasangan teratas per kata konteks yang disimpan:\n' +
    '# engine memotong daftar pengikut menjadi 10 saat load. Baris lama (skor 800-970, kurasi tangan)\n' +
    '# dipertahankan; baris hasil generator scripts/gen_corpus.mjs (skor 150-800) mengisi konteks baru.',
  1,
  generatedScores(bigramCounts, 1, 150, 800)
);
const trigramCtx = mergeWrite(
  'id_trigrams.tsv',
  '# Trigram (dua kata konteks -> kata berikutnya). Hanya 10 teratas per konteks disimpan.\n' +
    '# Baris kurasi tangan dipertahankan sesuai skornya; sisanya hasil scripts/gen_corpus.mjs.',
  2,
  generatedScores(trigramCounts, 2, 150, 300)
);
console.log(`bigrams: ${bigramCounts.size} generated pairs -> ${bigramCtx} contexts`);
console.log(`trigrams: ${trigramCounts.size} generated triples -> ${trigramCtx} contexts`);
