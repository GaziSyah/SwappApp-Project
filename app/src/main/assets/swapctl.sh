#!/system/bin/sh
# SwapMate swapctl.sh
# Usage: swapctl.sh ACTION SWAPFILE SIZE_MB STORAGE(internal|sd) SWAPPINESS LOOP_DEV
ACTION="$1"
SWAPFILE="$2"
SIZE_MB="$3"
STORAGE="$4"
SWAPPINESS="${5:-30}"
LOOP_DEV="$6"

log()  { echo "LOG $*"; }
fail() { echo "ERROR $*"; exit 1; }
cleanup_fail() { rm -f "$SWAPFILE"; fail "$1"; }

calc_prio() {
  L=$(grep zram /proc/swaps 2>/dev/null | head -n 1)
  if [ -n "$L" ]; then
    set -- $L
    Z="$5"
    case "$Z" in
      ''|*[!0-9-]*) echo 10; return ;;
    esac
    echo $((Z-1))
  else
    echo 10
  fi
}

apply_sysctl() {
  echo "$SWAPPINESS" > /proc/sys/vm/swappiness 2>/dev/null
  echo 50 > /proc/sys/vm/vfs_cache_pressure 2>/dev/null
}

attach_loop() {
  LD=$(losetup -f --show "$SWAPFILE" 2>/dev/null)
  if [ -z "$LD" ]; then
    FREE=$(losetup -f 2>/dev/null)
    if [ -n "$FREE" ] && losetup "$FREE" "$SWAPFILE" 2>/dev/null; then LD="$FREE"; fi
  fi
  echo "$LD"
}

do_create() {
  DIR=$(dirname "$SWAPFILE")
  mkdir -p "$DIR" || fail "mkdir gagal: $DIR"
  FS=$(stat -f -c %T "$DIR" 2>/dev/null)
  log "Filesystem: ${FS:-unknown}"
  case "$FS" in
    msdos|vfat|fat*)
      if [ "$SIZE_MB" -gt 4000 ]; then fail "FAT32 maksimal 4000 MB"; fi ;;
  esac
  swapoff "$SWAPFILE" 2>/dev/null
  rm -f "$SWAPFILE"
  SIZE_B=$((SIZE_MB*1048576))
  echo "PROGRESS 0"
  if fallocate -l "$SIZE_B" "$SWAPFILE" 2>/dev/null && [ "$(stat -c %s "$SWAPFILE" 2>/dev/null)" = "$SIZE_B" ]; then
    log "fallocate berhasil"
    echo "PROGRESS 100"
  else
    log "fallocate ditolak, memakai dd bs=4M"
    rm -f "$SWAPFILE"
    touch "$SWAPFILE" || fail "tidak bisa membuat file"
    CH=$((SIZE_MB/4)); i=0; LAST=-1
    while [ "$i" -lt "$CH" ]; do
      dd if=/dev/zero of="$SWAPFILE" bs=4M count=1 seek="$i" conv=notrunc 2>/dev/null || cleanup_fail "dd gagal (ruang penuh / FS menolak)"
      i=$((i+1))
      PCT=$((i*100/CH))
      if [ "$PCT" != "$LAST" ]; then echo "PROGRESS $PCT"; LAST=$PCT; fi
    done
  fi
  chmod 600 "$SWAPFILE"

  PRIO=$(calc_prio)
  PA="-p $PRIO"
  [ "$PRIO" -lt 0 ] && PA=""

  USE_LOOP=0
  [ "$STORAGE" = "sd" ] && USE_LOOP=1
  case "$FS" in
    ext*|f2fs) ;;
    *) USE_LOOP=1 ;;
  esac

  if [ "$USE_LOOP" = 0 ]; then
    if mkswap "$SWAPFILE" >/dev/null 2>&1 && swapon $PA "$SWAPFILE" 2>/dev/null; then
      echo "LOOP=none"
    else
      log "swapon langsung gagal, fallback ke loop device"
      swapoff "$SWAPFILE" 2>/dev/null
      USE_LOOP=1
    fi
  fi

  if [ "$USE_LOOP" = 1 ]; then
    LOOP_DEV=$(attach_loop)
    [ -z "$LOOP_DEV" ] && cleanup_fail "losetup gagal (kernel tanpa loop device?)"
    mkswap "$LOOP_DEV" >/dev/null 2>&1 || { losetup -d "$LOOP_DEV" 2>/dev/null; cleanup_fail "mkswap gagal"; }
    swapon $PA "$LOOP_DEV" 2>/dev/null || { losetup -d "$LOOP_DEV" 2>/dev/null; cleanup_fail "swapon gagal (kernel tanpa dukungan swap?)"; }
    echo "LOOP=$LOOP_DEV"
  fi

  apply_sysctl
  echo "LOG Prioritas swap: ${PRIO} | swappiness=${SWAPPINESS} | vfs_cache_pressure=50"
  echo "OK"
}

do_enable() {
  [ -e "$SWAPFILE" ] || fail "swapfile tidak ditemukan"
  if grep -q "$SWAPFILE" /proc/swaps 2>/dev/null; then echo OK; exit 0; fi
  PRIO=$(calc_prio)
  PA="-p $PRIO"
  [ "$PRIO" -lt 0 ] && PA=""
  if [ -n "$LOOP_DEV" ] && [ "$LOOP_DEV" != "none" ]; then
    LD=$(attach_loop)
    [ -z "$LD" ] && fail "losetup gagal"
    swapon $PA "$LD" 2>/dev/null || fail "swapon gagal"
    echo "LOOP=$LD"
  else
    swapon $PA "$SWAPFILE" 2>/dev/null || fail "swapon gagal"
    echo "LOOP=none"
  fi
  apply_sysctl
  echo OK
}

do_delete() {
  if [ -n "$LOOP_DEV" ] && [ "$LOOP_DEV" != "none" ]; then swapoff "$LOOP_DEV" 2>/dev/null; fi
  swapoff "$SWAPFILE" 2>/dev/null
  for L in $(losetup -a 2>/dev/null | grep "$SWAPFILE" | cut -d: -f1); do
    swapoff "$L" 2>/dev/null
    losetup -d "$L" 2>/dev/null
  done
  if [ -n "$LOOP_DEV" ] && [ "$LOOP_DEV" != "none" ]; then losetup -d "$LOOP_DEV" 2>/dev/null; fi
  rm -f "$SWAPFILE"
  if [ -e "$SWAPFILE" ]; then fail "file swap masih ada setelah dihapus"; fi
  echo OK
}

case "$ACTION" in
  create) do_create ;;
  enable) do_enable ;;
  delete) do_delete ;;
  *) fail "aksi tidak dikenal: $ACTION" ;;
esac
