#!/data/data/com.termux/files/usr/bin/sh
# ShadeSwipe 路 B 一键探测脚本（只读，绝不修改任何文件）
# 用法：在 Termux 里执行  sh /sdcard/shadeswipe/probe.sh
# 产物：/sdcard/shadeswipe/probe_result.txt（把内容回贴给 agent）

OUT=/sdcard/shadeswipe/probe_result.txt
mkdir -p /sdcard/shadeswipe 2>/dev/null

{
  echo "=== [1] root 检查 ==="
  su -c id 2>&1

  echo
  echo "=== [2] sqlite3 是否可用 ==="
  command -v sqlite3 2>&1 || echo "NO_SQLITE3"

  echo
  echo "=== [3] lspd 进程 ==="
  su -c 'ps -A | grep -i lspd' 2>&1

  echo
  echo "=== [4] /data/adb 下所有 db 文件 ==="
  su -c 'find /data/adb -maxdepth 5 -type f \( -name "*.db" -o -name "*.sqlite*" \) 2>/dev/null' 2>&1

  echo
  echo "=== [5] /data/adb/lspd 目录树 ==="
  su -c 'ls -laR /data/adb/lspd 2>/dev/null | head -80' 2>&1

  echo
  echo "=== [6] lspd 打开的文件描述符（含 db） ==="
  su -c 'ls -l /proc/$(pidof lspd)/fd 2>/dev/null | grep -iE "db|lsp"' 2>&1

  echo
  echo "=== [7] 数据库 schema（路径见 [4]/[6]，下面按常见路径逐一尝试） ==="
  for DB in /data/adb/lspd/data/modules.db /data/adb/lspd/modules.db /data/adb/lspd/data/lspd.db; do
    if su -c "test -f $DB" 2>/dev/null; then
      echo "--- FOUND $DB ---"
      su -c "PATH=$PATH sqlite3 $DB '.tables'" 2>&1
      echo "--- schema ---"
      su -c "PATH=$PATH sqlite3 $DB '.schema'" 2>&1
      echo "--- modules 全表 ---"
      su -c "PATH=$PATH sqlite3 -header -line $DB 'select * from modules;'" 2>&1
    fi
  done

  echo
  echo "=== [8] 如果上面都没找到数据库，列出所有含 lsp 的路径 ==="
  su -c 'find /data -maxdepth 4 -iname "*lsp*" 2>/dev/null | head -40' 2>&1
} > "$OUT" 2>&1

echo "DONE. 结果已写入 $OUT"
echo "请在 Termux 里执行下面这条把结果打印出来："
echo "  cat $OUT"
