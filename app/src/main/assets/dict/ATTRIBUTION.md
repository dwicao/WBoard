# Dictionary Corpus Attribution

The Indonesian prediction lexicons in this directory (`id_unigrams.tsv`,
`id_bigrams.tsv`, `id_trigrams.tsv`, `id_shorthands.tsv`) are built by
`scripts/build_real_corpus.py` from openly-licensed sources plus curated
hand-authored Indonesian entries:

- **OPUS TED2020 (`v1`, Indonesian `id`)** — Tiedemann, 2020 (`https://opus.nlpl.eu/TED2020.php`), talks released under Creative Commons Attribution-NonCommercial-NoDerivatives / CC-BY terms via TED; aggregated word/n-gram frequency statistics only (no verbatim sentences distributed).
- **OPUS News-Commentary (`v16`, Indonesian `id`)** — `https://opus.nlpl.eu/News-Commentary.php`, aggregated word/n-gram frequency statistics only.
- **OPUS Wikimedia (`v20230407`, Indonesian `id`)** — `https://opus.nlpl.eu/wikimedia.php`, derived from Wikimedia content licensed under **CC BY-SA 4.0**.
- **OPUS OpenSubtitles (`v2018`, Indonesian `id`)** — Lison & Tiedemann, 2016 (`https://opus.nlpl.eu/OpenSubtitles.php`), streamed conversational slice used for word/n-gram frequency statistics.
- **Tatoeba (`ind`)** — `https://tatoeba.org/en/downloads`, licensed under **CC BY 2.0 FR**.
- **FrequencyWords (`id_50k.txt`, 2018)** — `https://github.com/hermitdave/FrequencyWords`, data licensed under **CC BY-SA 4.0** (code MIT).
- **Colloquial Indonesian Lexicon (`kamus-alay`)** — Salsabila et al., 2018 (`https://github.com/nasalsabila/kamus-alay`), licensed under **MIT License**.

No raw sentences from the frozen evaluation set (`crates/wboard-core/tests/eval_sentences.txt`) are used during generation; the builder actively filters out any matching normalized sentence.

To regenerate:

```bash
python3 scripts/build_real_corpus.py
```
