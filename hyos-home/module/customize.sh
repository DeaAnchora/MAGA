[ "$ARCH" = arm64 ] || abort "ARM64 only"
[ "$API" -ge 35 ] || abort "Android 15 or higher required"
ui_print "MAGA Home requires Zygisk Next API 3 and MAGA framework scope"
set_perm_recursive "$MODPATH" 0 0 0755 0644
