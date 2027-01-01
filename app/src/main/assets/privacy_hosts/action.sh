#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"

if apply_hosts "action"; then
  echo "Flyme Privacy Hosts 已重载：$ACTIVE_RULES 条屏蔽规则生效中。"
  echo "规则文件：$RULES_FILE"
else
  echo "重载失败，请查看日志：$LOG_FILE"
  exit 1
fi
