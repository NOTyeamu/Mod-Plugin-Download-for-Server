#!/usr/bin/env bash
# Сборка одного проекта Gradle в CI. Если сборка упала — ошибки компиляции видны прямо на странице запуска
# (аннотации ::error), без скачивания логов.
set -o pipefail
dir="$1"
name="$(basename "$dir")"
log="/tmp/build-${name}.log"
if gradle -p "$dir" build --no-daemon --stacktrace 2>&1 | tee "$log"; then
  exit 0
fi
{ grep -E -A4 '\.java:[0-9]+: (error|ошибка)' "$log"; grep -A10 'What went wrong' "$log"; } | head -180 > "/tmp/err-${name}.txt" || true
split -l 20 "/tmp/err-${name}.txt" "/tmp/err-${name}-"
for f in /tmp/err-"${name}"-*; do
  [ -s "$f" ] || continue
  echo "::error title=${name}::$(sed -e ':a;N;$!ba' -e 's/%/%25/g;s/\r/%0D/g;s/\n/%0A/g' "$f")"
done
exit 1
