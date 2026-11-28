#!/system/bin/sh
# swapctl.sh - helper SwapFlex (dijalankan sebagai root lewat: su -> sh swapctl.sh <perintah> ...)
# Semua output akhir berupa baris "OK:<pesan>" atau "ERR:<pesan>".
# Baris "PROGRESS:<MB>" dikirim selama pembuatan file swap.

PATH="$PATH:/system/bin:/system/xbin:/vendor/bin:/sbin"
export PATH

CMD="$1"

tool() {
  if command -v "$1" >/dev/null 2>&1; then
    echo "$1"
  elif command -v busybox >/dev/null 2>&1 && busybox --list 2>/dev/null | grep -qx "$1"; then
    echo "busybox $1"
  else
    echo ""
  fi
}

SWAPON=$(tool swapon)
SWAPOFF=$(tool swapoff)
MKSWAP=$(tool mkswap)

# true jika path $1 terdaftar di /proc/swaps
in_swaps() {
  [ -r /proc/swaps ] || return 1
  while read f t s u p; do
    [ "$f" = "$1" ] && return 0
  done < /proc/swaps
  return 1
}

# Isi ZP dengan prioritas ZRAM yang sedang aktif (kosong jika tidak ada)
zram_prio() {
  ZP=""
  [ -r /proc/swaps ] || return 0
  while read f t s u p; do
    case "$f" in
      */zram*) ZP="$p"; break ;;
    esac
  done < /proc/swaps
}

# Pilih prioritas swapfile agar SELALU lebih rendah dari ZRAM.
# Default 10. Jika ZRAM berprioritas <= 10, turunkan lagi (atau pakai prioritas otomatis/negatif).
pick_prio() {
  PRIO=10
  zram_prio
  if [ -n "$ZP" ]; then
    if [ "$ZP" -le 10 ] 2>/dev/null; then
      if [ "$ZP" -gt 0 ]; then
        PRIO=$((ZP-1))
      else
        PRIO=""
      fi
    fi
  fi
}

# swapoff + verifikasi path sudah hilang dari /proc/swaps. Return 0 jika sukses, MSG berisi alasan jika gagal.
swapoff_verified() {
  F="$1"
  MSG=""
  if ! in_swaps "$F"; then
    return 0
  fi
  if [ -z "$SWAPOFF" ]; then
    MSG="perintah swapoff tidak ditemukan di perangkat ini"
    return 1
  fi
  OUT=$($SWAPOFF "$F" 2>&1)
  RC=$?
  i=0
  while in_swaps "$F" && [ $i -lt 15 ]; do
    sleep 1
    i=$((i+1))
  done
  if in_swaps "$F"; then
    MSG="swapoff gagal (kode $RC): $OUT. Path masih ada di /proc/swaps (kemungkinan RAM kosong tidak cukup untuk memindahkan isi swap kembali)"
    return 1
  fi
  return 0
}

do_create() {
  F="$2"
  N="$3"
  [ -n "$F" ] && [ -n "$N" ] || { echo "ERR:argumen create tidak lengkap"; exit 1; }
  [ -n "$MKSWAP" ] || { echo "ERR:perintah mkswap tidak ditemukan di perangkat ini"; exit 1; }
  D=$(dirname "$F")
  mkdir -p "$D" 2>/dev/null || { echo "ERR:gagal membuat direktori $D"; exit 1; }
  chmod 700 "$D" 2>/dev/null
  if in_swaps "$F"; then
    swapoff_verified "$F" || { echo "ERR:$MSG"; exit 1; }
  fi
  rm -f "$F"
  CH=16
  i=0
  while [ $i -lt $N ]; do
    C=$CH
    REM=$((N-i))
    [ $REM -lt $C ] && C=$REM
    if ! dd if=/dev/zero of="$F" bs=1048576 count=$C seek=$i conv=notrunc 2>/dev/null; then
      rm -f "$F"
      echo "ERR:dd gagal menulis file (ruang penyimpanan penuh?). File parsial sudah dibersihkan"
      exit 1
    fi
    i=$((i+C))
    echo "PROGRESS:$i"
  done
  sync
  chmod 600 "$F"
  OUT=$($MKSWAP "$F" 2>&1)
  if [ $? -ne 0 ]; then
    rm -f "$F"
    echo "ERR:mkswap gagal: $OUT"
    exit 1
  fi
  echo "OK:created"
}

do_swapon() {
  F="$2"
  [ -f "$F" ] || { echo "ERR:file swap tidak ditemukan: $F"; exit 1; }
  [ -n "$SWAPON" ] || { echo "ERR:perintah swapon tidak ditemukan di perangkat ini"; exit 1; }
  chmod 600 "$F" 2>/dev/null
  if in_swaps "$F"; then
    echo "OK:already-active"
    exit 0
  fi
  pick_prio
  if [ -n "$PRIO" ]; then
    OUT=$($SWAPON -p "$PRIO" "$F" 2>&1)
    RC=$?
  else
    OUT=$($SWAPON "$F" 2>&1)
    RC=$?
  fi
  if [ $RC -ne 0 ] || ! in_swaps "$F"; then
    # fallback: beberapa toolbox lama tidak mendukung -p (prioritas otomatis tetap lebih rendah dari ZRAM)
    OUT2=$($SWAPON "$F" 2>&1)
    RC2=$?
    if [ $RC2 -ne 0 ] || ! in_swaps "$F"; then
      echo "ERR:swapon gagal: $OUT $OUT2 (kernel mungkin tidak mendukung swapfile di filesystem ini)"
      exit 1
    fi
    PRIO="auto"
  fi
  [ -n "$PRIO" ] || PRIO="auto"
  echo "OK:prio=$PRIO zram_prio=${ZP:-none}"
}

do_swapoff() {
  F="$2"
  if swapoff_verified "$F"; then
    echo "OK:swapoff-verified"
  else
    echo "ERR:$MSG"
    exit 1
  fi
}

do_delete() {
  F="$2"
  [ -n "$F" ] || { echo "ERR:path kosong"; exit 1; }
  SIZE=0
  if [ -e "$F" ]; then
    SIZE=$(stat -c %s "$F" 2>/dev/null)
    [ -n "$SIZE" ] || SIZE=$(wc -c < "$F" 2>/dev/null)
    [ -n "$SIZE" ] || SIZE=0
  fi
  # 1. swapoff dulu & verifikasi
  if ! swapoff_verified "$F"; then
    echo "ERR:$MSG"
    exit 1
  fi
  # 2. hapus paksa
  rm -f "$F" 2>/dev/null
  if [ -e "$F" ]; then
    chattr -i "$F" 2>/dev/null
    rm -f "$F" 2>/dev/null
  fi
  # 3. verifikasi
  if [ -e "$F" ]; then
    echo "ERR:rm -f gagal, file masih ada (filesystem read-only atau file terkunci/immutable)"
    exit 1
  fi
  rmdir "$(dirname "$F")" 2>/dev/null
  echo "OK:freed=$SIZE"
}

do_tune() {
  SW="$2"
  VFS="$3"
  echo "$SW" > /proc/sys/vm/swappiness 2>/dev/null || { echo "ERR:gagal menulis vm.swappiness"; exit 1; }
  echo "$VFS" > /proc/sys/vm/vfs_cache_pressure 2>/dev/null || { echo "ERR:gagal menulis vm.vfs_cache_pressure"; exit 1; }
  echo "OK:swappiness=$(cat /proc/sys/vm/swappiness) vfs_cache_pressure=$(cat /proc/sys/vm/vfs_cache_pressure)"
}

do_dropcaches() {
  sync
  echo 3 > /proc/sys/vm/drop_caches 2>/dev/null || { echo "ERR:gagal menulis drop_caches"; exit 1; }
  echo "OK:caches-dropped"
}

do_zraminfo() {
  Z=/sys/block/zram0
  if [ ! -d "$Z" ]; then
    echo "OK:no-zram"
    exit 0
  fi
  echo "ALGOS:$(cat $Z/comp_algorithm 2>/dev/null)"
  echo "DISKSIZE:$(cat $Z/disksize 2>/dev/null)"
  echo "OK:zram"
}

do_zram() {
  MB="$2"
  ALGO="$3"
  Z=/sys/block/zram0
  [ -d "$Z" ] || { echo "ERR:zram0 tidak ditemukan (kernel tanpa ZRAM)"; exit 1; }
  [ -n "$MKSWAP" ] && [ -n "$SWAPON" ] || { echo "ERR:mkswap/swapon tidak tersedia"; exit 1; }
  DEV=/dev/block/zram0
  [ -e "$DEV" ] || DEV=/dev/zram0
  [ -e "$DEV" ] || { echo "ERR:node perangkat zram0 tidak ditemukan"; exit 1; }
  zram_prio
  OLDP="$ZP"
  NEWP=32758
  if [ -n "$OLDP" ] && [ "$OLDP" -gt 10 ] 2>/dev/null; then NEWP="$OLDP"; fi
  if in_swaps "$DEV"; then
    swapoff_verified "$DEV" || { echo "ERR:tidak bisa mematikan ZRAM: $MSG"; exit 1; }
  fi
  echo 1 > $Z/reset 2>/dev/null || { echo "ERR:gagal reset zram"; exit 1; }
  if [ -n "$ALGO" ] && [ -w $Z/comp_algorithm ]; then
    echo "$ALGO" > $Z/comp_algorithm 2>/dev/null || echo "WARN:algoritma $ALGO ditolak kernel"
  fi
  echo $((MB*1048576)) > $Z/disksize 2>/dev/null || { echo "ERR:gagal menyetel ukuran ZRAM"; exit 1; }
  OUT=$($MKSWAP "$DEV" 2>&1) || { echo "ERR:mkswap zram gagal: $OUT"; exit 1; }
  OUT=$($SWAPON -p "$NEWP" "$DEV" 2>&1) || OUT=$($SWAPON "$DEV" 2>&1) || { echo "ERR:swapon zram gagal: $OUT"; exit 1; }
  echo "OK:zram=${MB}MB algo=$(cat $Z/comp_algorithm 2>/dev/null) prio=$NEWP"
}

case "$CMD" in
  create)     do_create "$@" ;;
  swapon)     do_swapon "$@" ;;
  swapoff)    do_swapoff "$@" ;;
  delete)     do_delete "$@" ;;
  tune)       do_tune "$@" ;;
  dropcaches) do_dropcaches "$@" ;;
  zraminfo)   do_zraminfo "$@" ;;
  zram)       do_zram "$@" ;;
  *) echo "ERR:perintah tidak dikenal: $CMD"; exit 2 ;;
esac
