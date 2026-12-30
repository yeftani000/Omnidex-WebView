package com.example.omnidex

import android.content.Context
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit

/**
 * UI language. Source strings in the code are English (default); when the language is "id" every Text() goes through
 * [Lang.t], which looks the English text up in [TABLE] (exact match, or a template with {0},{1} placeholders).
 * To translate a new string: add ("English text" to "Teks Indonesia") to TABLE.
 */
object Lang {
    val code = mutableStateOf("en")

    fun init(ctx: Context) { code.value = ctx.getSharedPreferences("omnidex", 0).getString("lang", "en") ?: "en" }
    fun set(ctx: Context, c: String) {
        code.value = c
        ctx.getSharedPreferences("omnidex", 0).edit().putString("lang", c).apply()
    }

    private class Tpl(val re: Regex, val out: String, val n: Int)

    private val exact: Map<String, String> by lazy { TABLE.filter { !it.first.contains("{0}") }.toMap() }
    private val templates: List<Tpl> by lazy {
        TABLE.filter { it.first.contains("{0}") }.map { (en, id) ->
            val parts = en.split(Regex("""\{\d+\}"""))
            val re = Regex(parts.joinToString("(.*?)") { Regex.escape(it) }, RegexOption.DOT_MATCHES_ALL)
            Tpl(re, id, parts.size - 1)
        }.sortedByDescending { it.re.pattern.length }
    }

    /** Translates [s] to the current UI language (no-op for English). */
    fun t(s: String): String {
        if (code.value != "id") return s
        exact[s]?.let { return it }
        for (tp in templates) {
            val m = tp.re.matchEntire(s) ?: continue
            var out = tp.out
            for (i in 0 until tp.n) out = out.replace("{$i}", m.groupValues[i + 1])
            return out
        }
        return s
    }
}

/** Same-package Text: wins over androidx.compose.material3.Text (star import) and translates plain Strings. */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    style: TextStyle = LocalTextStyle.current,
) {
    androidx.compose.material3.Text(
        Lang.t(text), modifier, color, fontSize, fontStyle, fontWeight, fontFamily, letterSpacing, textDecoration,
        textAlign, lineHeight, overflow, softWrap, maxLines, minLines, style = style
    )
}

private val TABLE: List<Pair<String, String>> = listOf(
    "Flip to {0}" to "Balik ke {0}",
    "Select a card" to "Pilih kartu",
    "Search effect text" to "Cari teks efek",
    "Effect text" to "Teks efek",
    "Choose Spirit" to "Pilih Spirit",
    "+ Choose Spirit & Champion" to "+ Pilih Spirit & Champion",
    "Side by side" to "Berdampingan",
    "Facing" to "Berhadapan",
    "Stacked" to "Bertumpuk",
    "Card not found." to "Kartu tidak ditemukan.",
    "Deck builder" to "Deck builder",
    "Search Spirit" to "Cari Spirit",
    "Decks" to "Deck",
    "Copy" to "Salin",
    "Share" to "Bagikan",
    "Save file" to "Simpan file",
    "Import" to "Impor",
    "Validating…" to "Memvalidasi…",
    "Decklist copied." to "Decklist disalin.",
    "Deck saved." to "Deck tersimpan.",
    "New deck" to "Deck baru",
    "Rename" to "Ganti nama",
    "Import decklist" to "Impor decklist",
    "Paste decklist (# main, # material, ...)" to "Tempel decklist (# main, # material, ...)",
    "From file…" to "Dari file…",
    "Merge" to "Gabung",
    "Replace" to "Ganti",
    "Add cards" to "Tambah kartu",
    "Deck ({0})" to "Deck ({0})",
    "Main deck" to "Main deck",
    "Material deck" to "Material deck",
    "Sideboard" to "Sideboard",
    "Main deck ({0})" to "Main deck ({0})",
    "Material deck ({0})" to "Material deck ({0})",
    "Sideboard ({0})" to "Sideboard ({0})",
    "The deck is empty. Search cards and add them, or import a decklist." to "Deck masih kosong. Cari kartu lalu tambahkan, atau impor decklist.",
    "Move to {0}" to "Pindah ke {0}",
    "Remove" to "Hapus",
    "More" to "Lainnya",
    "In deck: {0}" to "Di deck: {0}",
    "+ Main" to "+ Main",
    "+ Material" to "+ Material",
    "+ Side" to "+ Side",
    "Load more" to "Muat lebih banyak",
    "Loading…" to "Memuat…",
    "Set damage" to "Atur damage",
    "Navigation rail (tablet)" to "Rel navigasi (tablet)",
    "Left" to "Kiri",
    "Right" to "Kanan",
    "shown on page" to "tampil di halaman",
    "recent request" to "request terbaru",
    "Page: {0}" to "Halaman: {0}",
    "Select a rule page" to "Pilih halaman aturan",
    "Editions" to "Edisi",
    "Legality" to "Legalitas",
    "Failed to load cards: {0}" to "Gagal memuat kartu: {0}",
    "Search cards (name)" to "Cari kartu (nama)",
    "Delete" to "Hapus",
    "Type" to "Tipe",
    "Element" to "Elemen",
    "Cache {0} imgs • {1} KB (clear)" to "Cache {0} gbr • {1} KB (hapus)",
    "Try again" to "Coba lagi",
    "{0} / {1} cards" to "{0} / {1} kartu",
    "All cards loaded." to "Semua kartu sudah dimuat.",
    "No cards found." to "Tidak ada kartu ditemukan.",
    "All" to "Semua",
    "Close" to "Tutup",
    "Legality" to "Legalitas",
    "Editions (tap to change image)" to "Edisi (ketuk untuk ganti gambar)",
    "Related" to "Terkait",
    "Exit fullscreen" to "Keluar layar penuh",
    "History" to "Riwayat",
    "Dice / coin" to "Dadu / koin",
    "New game" to "Game baru",
    "New game?" to "Game baru?",
    "Damage and all counters reset to 0. Names, champions and levels are kept." to "Damage dan semua counter direset ke 0. Nama, champion, dan level tetap.",
    "Cancel" to "Batal",
    "DEFEATED • damage ≥ Life {0}" to "KALAH • damage ≥ Life {0}",
    "Life left {0} / {1}" to "Sisa Life {0} / {1}",
    "Player name" to "Nama pemain",
    "Name → {0}" to "Nama → {0}",
    "Life (top champion card)" to "Life (kartu champion teratas)",
    "Lv {0} — enter the champion's Life (no card data)" to "Lv {0} — masukkan Life champion (data kartu belum ada)",
    "{0} (card data):" to "{0} (data kartu):",
    "No data for Lv {0} in {1}." to "Tidak ada data Lv {0} untuk {1}.",
    "Change Spirit…" to "Ganti Spirit…",
    "Change champion (other lineage)…" to "Ganti champion (lineage lain)…",
    "Enter Life manually" to "Isi Life manual",
    "{0}: changed champion → {1} Lv {2} (Life {3})" to "{0}: ganti champion → {1} Lv {2} (Life {3})",
    "{0}: changed champion → {1}" to "{0}: ganti champion → {1}",
    "{0}: removed counter {1}" to "{0}: hapus counter {1}",
    "+ Choose {0}" to "+ Pilih {0}",
    "Add counter" to "Tambah counter",
    "From the champion's cards (tap to add)" to "Dari kartu champion (tap untuk tambah)",
    "Official counters (Comprehensive Rules)" to "Counter resmi (Comprehensive Rules)",
    "Already used in this game" to "Sudah dipakai di game ini",
    "Counter name (empty = generic Counter)" to "Nama counter (kosong = Counter generic)",
    "Add (generic)" to "Tambah (generic)",
    "Add" to "Tambah",
    "Name" to "Nama",
    "Save" to "Simpan",
    "Failed to load champion list: {0}" to "Gagal memuat daftar champion: {0}",
    "Choose champion" to "Pilih champion",
    "Search, e.g. Lorraine / Merlin" to "Cari, mis. Lorraine / Merlin",
    "Spirit data not found. Enter Life manually (tap the Life left text)." to "Data Spirit tidak ditemukan. Isi Life manual (tap teks Sisa Life).",
    "Failed to load Spirits: {0}" to "Gagal memuat Spirit: {0}",
    "Choose Spirit (Lv 0)" to "Pilih Spirit (Lv 0)",
    "No changes yet." to "Belum ada perubahan.",
    "Undo last" to "Undo terakhir",
    "Dice & coin" to "Dadu & koin",
    "Heads" to "Kepala",
    "Tails" to "Ekor",
    "Coin" to "Koin",
    "First turn: {0}" to "Giliran pertama: {0}",
    "Random player" to "Pemain acak",
    "Cards" to "Kartu",
    "Profile" to "Profil",
    "No login session to save yet. Log in first." to "Belum ada sesi login untuk disimpan. Login dulu.",
    "Session saved (encrypted). Keep this file somewhere safe." to "Sesi tersimpan (terenkripsi). Simpan file ini di tempat aman.",
    "Failed to save: {0}" to "Gagal menyimpan: {0}",
    "Failed to read file: {0}" to "Gagal membaca file: {0}",
    "No file" to "Tidak ada file",
    "Wrong passphrase or damaged file" to "Passphrase salah atau file rusak",
    "Session restored." to "Sesi dipulihkan.",
    "this page" to "halaman ini",
    "logged-in account" to "akun login",
    "links on page" to "link di halaman",
    "Back" to "Kembali",
    "Reload" to "Muat ulang",
    "Home" to "Beranda",
    "Settings" to "Pengaturan",
    "Google refused sign-in inside the app." to "Google menolak login di dalam aplikasi.",
    "Enable compatibility mode" to "Aktifkan mode kompatibel",
    "Sign in with Chrome" to "Login lewat Chrome",
    "View event #{0} stats in Tools" to "Lihat statistik event #{0} di Tools",
    "  Sign-in window" to "  Jendela login",
    "Session file passphrase" to "Passphrase file sesi",
    "Create a passphrase to encrypt" to "Buat passphrase untuk enkripsi",
    "Done" to "Selesai",
    "Get IDs from Omnidex" to "Ambil ID dari Omnidex",
    "IDs from the Omnidex tab" to "ID dari tab Omnidex",
    "No IDs found yet. Open a profile or event page in the Omnidex tab (and log in), then try again." to "Belum ada ID ditemukan. Buka halaman profil atau event di tab Omnidex (dan login), lalu coba lagi.",
    "Failed to load the rules list: {0}" to "Gagal memuat daftar aturan: {0}",
    "Last updated: {0}" to "Update terakhir: {0}",
    "Loading…" to "Memuat…",
    "New rules detected and updated ({0}). See the Changelog below." to "Aturan baru terdeteksi dan sudah diperbarui ({0}). Lihat Changelog di bawah.",
    "Search rules / keyword" to "Cari aturan / keyword",
    "Offline: {0} pages" to "Offline: {0} halaman",
    "Download all" to "Unduh semua",
    "Titles" to "Judul",
    "Text matches ({0})" to "Isi teks ({0})",
    "No results in downloaded pages. Tap “Download all” for full-text search." to "Tidak ada hasil di halaman yang sudah diunduh. Tekan “Unduh semua” untuk pencarian teks penuh.",
    "Latest changelog / rulings" to "Changelog / Ruling terbaru",
    "Rule changes, errata and clarifications." to "Daftar perubahan aturan, errata, dan klarifikasi.",
    "Other official documents" to "Dokumen resmi lain",
    "Couldn't load the page (offline?): {0}" to "Tidak bisa memuat halaman (offline?): {0}",
    "Player #{0} is not in this event" to "Player #{0} tidak ada di event ini",
    "Load profile" to "Muat profil",
    "The scores above are the season scores from that event. Other stats (events attended, matches won, NQP) are not in the public API yet." to "Skor di atas adalah skor musim dari event tersebut. Statistik lain (events attended, matches won, NQP) belum ada di API publik.",
    "Season ended" to "Musim selesai",
    "Ends in {0} days" to "Berakhir dalam {0} hari",
    "Search" to "Cari",
    "Players" to "Pemain",
    "Standings not available." to "Standings tidak tersedia.",
    "Pairings not available." to "Pairings tidak tersedia.",
    "Decklist not available yet." to "Decklist belum tersedia.",
    "Tap to view the deck" to "Ketuk untuk lihat deck",
    "Validate" to "Validasi",
    "❌ Invalid:\n" to "❌ Tidak valid:\n",
    "Enter Player ID and Event ID" to "Isi Player ID dan Event ID",
    "GitHub repo not set. Enter it in Settings (format: owner/repo)." to "Repo GitHub belum diatur. Isi di Pengaturan (format: pemilik/nama-repo).",
    "Failed to check for updates" to "Gagal memeriksa update",
    "Release not found. Make sure the repo is public and has a GitHub Release." to "Rilis tidak ditemukan. Pastikan repo publik dan sudah ada GitHub Release.",
    "Download failed (HTTP {0})" to "Unduh gagal (HTTP {0})",
    "Empty response" to "Respons kosong",
    "Download failed" to "Unduh gagal",
    "Checking for updates…" to "Memeriksa update…",
    "You're up to date" to "Sudah versi terbaru",
    "Installed version: {0}" to "Versi terpasang: {0}",
    "Update available: {0}" to "Update tersedia: {0}",
    "Installed {0} → {1}" to "Terpasang {0} → {1}",
    "The update installs over the old app; your login and data are kept." to "Pembaruan menimpa aplikasi lama; login dan data tetap ada.",
    "Download & install" to "Unduh & pasang",
    "View on GitHub" to "Lihat di GitHub",
    "Later" to "Nanti",
    "Downloading update… {0}%" to "Mengunduh update… {0}%",
    "Allow installation" to "Izinkan pemasangan",
    "Turn on “Allow from this source” for Omnidex GA in the settings that open, go back to the app, then tap Continue." to "Aktifkan “Izinkan dari sumber ini” untuk Omnidex GA di pengaturan yang terbuka, kembali ke aplikasi, lalu tekan Lanjut.",
    "Continue" to "Lanjut",
    "Update failed" to "Update gagal",
    "Life data not found for {0}." to "Data Life tidak ditemukan untuk {0}.",
    "Date: {0}" to "Tanggal: {0}",
    "Category: {0} • {1}" to "Kategori: {0} • {1}",
    "Players: {0}" to "Pemain: {0}",
    "Change: {0}" to "Perubahan: {0}",
    "Rank {0} • Country #{1}" to "Rank {0} • Negara #{1}",
    "Rules" to "Aturan",
    "Open in Chrome" to "Buka di Chrome",
    "Language" to "Bahasa",
    "Sign-in" to "Login",
    "Google sign-in compatibility mode" to "Mode kompatibel login Google",
    "Makes the WebView look like Chrome so Google allows sign-in. Not an official Google feature; it may stop working at any time." to "Membuat WebView tampil seperti Chrome supaya Google mengizinkan login. Bukan fitur resmi Google; bisa berhenti bekerja sewaktu-waktu.",
    "Login session" to "Sesi login",
    "WebView cookies are lost when the app is uninstalled. Save the session to an encrypted file and restore it after reinstalling. Best effort: if the site stores tokens elsewhere you may need to sign in again." to "Cookie WebView hilang saat aplikasi di-uninstall. Simpan sesi ke file terenkripsi, lalu pulihkan setelah install ulang. Terbaik-usaha: bila situs menyimpan token di tempat lain, mungkin perlu login ulang.",
    "Save login session to file…" to "Simpan sesi login ke file…",
    "Restore session from file…" to "Pulihkan sesi dari file…",
    "Log out / clear cookies" to "Logout / hapus cookie",
    "App updates" to "Pembaruan aplikasi",
    "GitHub repo (owner/name)" to "Repo GitHub (pemilik/nama)",
    "Check for updates (version {0})" to "Cek update (versi {0})",
    "Image cache" to "Cache gambar",
    "{0} images • {1} KB" to "{0} gambar • {1} KB",
    "Clear image cache" to "Hapus cache gambar",
    "Installed size: {0} MB" to "Ukuran: {0} MB",
    "Optional: type an Indonesian or English UI; card names and rules text stay in English." to "Opsional: antarmuka Indonesia atau Inggris; nama kartu dan teks aturan tetap berbahasa Inggris.",
    "About" to "Tentang",
    "Omnidex GA — wrapper for omni.gatcg.com with Grand Archive tools." to "Omnidex GA — pembungkus omni.gatcg.com dengan alat bantu Grand Archive."
)
