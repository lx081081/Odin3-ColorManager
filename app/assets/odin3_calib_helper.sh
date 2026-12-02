#!/system/bin/sh
# SPDX-License-Identifier: GPL-3.0-only
# AYN Odin 3 (SM8750 / CQ8725S, icna3520 AMOLED) Hardware Calibration Device Engine.
# Runs under ADB/Shizuku shell (when SELinux Permissive) or OdinSettings Root (PServerBinder).
panel_key=icna3520_amoled_panel_with_DSC
panel_file=qdcm_calib_data_icna3520_amoled_panel_with_DSC.json
display_dir=/data/vendor/display
target="$display_dir/$panel_file"
state_dir="$display_dir/.odin3-colorcalib"
record="$state_dir/record"
original="$state_dir/original"
umask 077

die() { printf '%s\n' "ERROR: $2" >&2; exit "$1"; }
digest() {
    line=$(sha256sum "$1") || return 1
    printf '%s\n' "${line%% *}"
}
bundled_profile() {
    # Verified measured CIE 2015 2deg D65 profiles (SM8750 V3 HPM: 7-mode & Odin3-ColorCalib 3-mode).
    case "$1" in
        5d1f53c899d08d17fea8d3e63a9016b6579c869e3202e224e52fa34843dc0b25|\
        abe6735791f52970573cade1343f8e212e6e20f685e7f46ccaf54cb3f77bb07d) return 0 ;;
        *) return 1 ;;
    esac
}
validate_profile() {
    LC_ALL=C awk -v panel="$panel_key" '
# AOSP ships awk. Read JSON structurally, including the byte-swapped QDCM tables.
function fail(msg) { gsub(SUBSEP,"/",msg); print "Invalid QDCM: " msg > "/dev/stderr"; exit 1 }
function space() { while (substr(doc,pos,1) ~ /^[ \t\r\n]$/) pos++ }
function string_value(    rest,out,n,c,e,h,i,code) {
    rest=substr(doc,++pos); out=""
    while (match(rest,/["\\[:cntrl:]]/)) {
        n=RSTART; c=substr(rest,n,1)
        out=out substr(rest,1,n-1); pos+=n
        if (c=="\"") return out
        if (c!="\\") fail("control character in string")
        e=substr(rest,++n,1); pos++
        if (e=="u") {
            h=toupper(substr(rest,n+1,4))
            if (length(h)!=4 || h ~ /[^0-9A-F]/) fail("invalid Unicode escape")
            code=0
            for (i=1;i<=4;i++) code=code*16+index("0123456789ABCDEF",substr(h,i,1))-1
            out=out (code<128 ? sprintf("%c",code) : "\\u" h)
            n+=4; pos+=4
        } else {
            if (!(e in escapes)) fail("invalid escape")
            out=out escapes[e]
        }
        rest=substr(rest,n+1)
    }
    fail("unterminated string")
}
function value(path,depth,    c,key,i,closechar,literal) {
    if (depth>96 || path in kind) fail("duplicate or excessively nested field")
    space(); c=substr(doc,pos,1)
    if (c=="{" || c=="[") {
        kind[path]=(c=="{" ? "object":"array"); closechar=(c=="{" ? "}":"]")
        pos++; space()
        if (substr(doc,pos,1)==closechar) { pos++; return }
        for (i=0;;i++) {
            space()
            if (closechar=="}") {
                if (substr(doc,pos,1)!="\"") fail("expected object key")
                key=string_value()
                if (key ~ /[[:cntrl:]]/) fail("control character in key")
                space(); if (substr(doc,pos++,1)!=":") fail("expected colon")
            } else key=i
            value(path SUBSEP key,depth+1)
            space(); c=substr(doc,pos++,1)
            if (c==closechar) return
            if (c!=",") fail("expected separator")
        }
    }
    if (c=="\"") { kind[path]="string"; val[path]=string_value(); return }
    if (!match(substr(doc,pos),/^(true|false|null|-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?)/)) fail("invalid value")
    literal=substr(doc,pos,RLENGTH); pos+=RLENGTH
    kind[path]=(literal ~ /^[-0-9]/ ? "number" : "literal"); val[path]=literal
}
function parse(input,path) {
    doc=input; pos=1; value(path,0); space()
    if (pos<=length(doc) || kind[path]!="object") fail("expected one JSON object")
}
function field(path,type) {
    if (kind[path]!=type) fail("missing or mistyped " path)
    return val[path]
}
function decode(path,prefix,    h,out,i,n,block,decoded,j,blocklen) {
    h=toupper(field(path,"string")); n=length(h)
    if (!n || n%2 || h ~ /[^0-9A-F]/) fail("invalid encoded table")
    out=""; i=1
    if (n%4) { out=octet[substr(h,1,2)]; i=3 }
    for (;i<=n;i+=512) {
        block=substr(h,i,512); blocklen=length(block); decoded=""
        for (j=1;j<=blocklen;j+=4)
            decoded=decoded octet[substr(block,j+2,2)] octet[substr(block,j,2)]
        out=out decoded
    }
    parse(out,prefix)
}
function table(path,count,limit,    csv,a,i,n) {
    if (checked[path]) return
    csv=field(path,"string"); sub(/,$/,"",csv)
    n=split(csv,a,",")
    if (n!=count) fail("wrong LUT length at " path)
    for (i=1;i<=n;i++) if (a[i] !~ /^[0-9]+$/ || a[i]+0>limit) fail("out-of-range LUT sample")
    checked[path]=1
}
function check_block(name,count,limit,    base,m,bind,ref,i,mode) {
    base="shared" SUBSEP name
    decode("profile" SUBSEP "Common" SUBSEP name,base)
    if (field(base SUBSEP "numEntries","number")+0!=count) fail(name " size")
    for (i=1;i<=mode_count;i++) {
        mode=modes[i]; m="profile" SUBSEP panel SUBSEP mode; bind="binding" SUBSEP mode SUBSEP name
        decode(m SUBSEP name,bind)
        if (field(bind SUBSEP "enable","literal")!="true" || field(bind SUBSEP "numEntries","number")+0!=count) fail(mode " " name)
        if (name=="PostBlendGamut") {
            ref=field(bind SUBSEP "Custom","number")
            if (ref !~ /^[0-9]+$/) fail("invalid gamut index")
            table(base SUBSEP "Custom" SUBSEP ref,count*3,limit)
        } else {
            if (field(bind SUBSEP "HPM","literal")!="true") fail("HPM disabled")
            ref=field(bind SUBSEP "Predefined","string")
            table(base SUBSEP "Predefined" SUBSEP ref,count,limit)
        }
    }
}
BEGIN {
    for (i=0;i<=255;i++) octet[sprintf("%02X",i)]=sprintf("%c",i)
    escapes["\""]="\""; escapes["\\"]="\\"; escapes["/"]="/"
    escapes["b"]="\b"; escapes["f"]="\f"; escapes["n"]="\n"; escapes["r"]="\r"; escapes["t"]="\t"
    split("sRGB P3 HDR Native",modes)
    split("sRGB_Enhance P3_Enhance HDR_Enhance",enh_modes)
    split("sRGB_Clamp P3_sRGB_Clamp HDR_sRGB_Clamp",clamp_modes)
    split("sRGB_Native_D65 P3_Native_D65 HDR_Native_D65",nat_modes)
    split("sRGB_Cinema_P3 P3_Cinema_P3 HDR_Cinema_P3",cinema_modes)
    split("sRGB_BT1886 P3_BT1886 HDR_BT1886",bt1886_modes)
    split("sRGB_HDR_Bright_Enh P3_HDR_Bright_Enh HDR_Bright_Enh",hdrbe_modes)
    mode_count=4
    hdr_count=1
    hdr_modes[1]="HDR"
}
function add_triplet(arr, ri, label,    i, found, m) {
    found=0
    for (i=1;i<=3;i++) if (("profile" SUBSEP panel SUBSEP arr[i]) in kind) found++
    if (found>0 && found!=3) fail("incomplete " label " mode set")
    if (found==3) {
        for (i=1;i<=3;i++) {
            m=arr[i]
            if (field("profile" SUBSEP panel SUBSEP m SUBSEP "Applicability" SUBSEP "RenderIntent","number")+0!=ri) fail(m " requires RenderIntent " ri)
            modes[++mode_count]=m
        }
        hdr_modes[++hdr_count]=arr[3]
    }
}
{ data=data $0 "\n" }
END {
    parse(data,"profile")
    if (field("profile" SUBSEP "Version","number")+0!=3) fail("requires Version 3")
    add_triplet(enh_modes, 2, "Enhance")
    add_triplet(clamp_modes, 256, "sRGB_Clamp")
    add_triplet(nat_modes, 257, "Native_D65")
    add_triplet(cinema_modes, 258, "Cinema_P3")
    add_triplet(bt1886_modes, 259, "BT1886_sRGB")
    add_triplet(hdrbe_modes, 260, "HDR_Bright_Enh")
    check_block("PostBlendIGC",385,65535)
    check_block("PostBlendGC",1280,1023)
    check_block("PostBlendGamut",4913,4095)
    for (i=1;i<=hdr_count;i++) {
        hm=hdr_modes[i]
        decode("profile" SUBSEP panel SUBSEP hm SUBSEP "PostBlendHdrBlob","hdr_" i)
        if (!length(field("hdr_" i SUBSEP "blob","string"))) fail("missing " hm " configuration")
    }
}
' "$1"
}

# E-EDID base block parser for icna3520 AMOLED descriptor (tag 0xFC or 0xFE).
edid_panel_name() {
    od -A n -v -t u1 -N 128 "$1" 2>/dev/null | LC_ALL=C awk '
        { for (i=1; i<=NF; i++) { byte[n++]=$i+0; sum+=$i } }
        END {
            if (n!=128 || sum%256 || byte[0]!=0 || byte[7]!=0) exit
            for (i=1; i<=6; i++) if (byte[i]!=255) exit
            for (d=54; d<=108; d+=18) {
                if (byte[d] || byte[d+1] || byte[d+2] || byte[d+4]) continue
                tag=byte[d+3]
                if (tag!=252 && tag!=254) continue
                name=""
                for (i=d+5; i<d+18; i++) {
                    c=byte[i]
                    if (c==0 || c==10) break
                    if (c<32 || c>126) { name=""; break }
                    name=name sprintf("%c",c)
                }
                sub(/ +$/,"",name)
                if (tag==252 && name!="") monitor=name
                if (tag==254 && tolower(name) ~ /^icna[0-9]/) panel_text=name
            }
            if (monitor!="") print monitor
            else if (panel_text!="") print panel_text
        }'
}

active_panel() {
    panel=''; panel_source=''; panel_timing=''
    for connector in /sys/class/drm/card*-DSI-1; do
        [ -d "$connector" ] || continue
        if [ -r "$connector/status" ] && [ "$(cat "$connector/status")" != connected ]; then continue; fi
        for attr in panel_name panel_info msm_fb_panel_info; do
            [ -r "$connector/$attr" ] || continue
            if [ "$attr" = panel_name ]; then
                panel=$(head -n 1 "$connector/$attr")
            else
                panel=$(sed -n 's/^[[:space:]]*panel_name[[:space:]]*[=:][[:space:]]*//p' "$connector/$attr" | head -n 1)
            fi
            if [ -n "$panel" ]; then panel_source="DSI-1/$attr"; return; fi
        done
    done
    for prop in vendor.display.primary_panel ro.boot.primary_panel; do
        panel=$(getprop "$prop")
        if [ -n "$panel" ]; then panel_source=$prop; return; fi
    done
    if [ -r /sys/class/graphics/fb0/msm_fb_panel_info ]; then
        panel=$(sed -n 's/^[[:space:]]*panel_name[[:space:]]*[=:][[:space:]]*//p' /sys/class/graphics/fb0/msm_fb_panel_info | head -n 1)
        if [ -n "$panel" ]; then panel_source=fb0/msm_fb_panel_info; return; fi
    fi
    for connector in /sys/class/drm/card*-DSI-1; do
        [ -r "$connector/edid" ] && [ "$(cat "$connector/status" 2>/dev/null)" = connected ] || continue
        panel=$(edid_panel_name "$connector/edid")
        [ -n "$panel" ] || continue
        panel_source=DSI-1/edid
        if grep -qx '1080x1920x120cmd' "$connector/modes" 2>/dev/null; then
            panel_timing=1080x1920x120cmd
        elif grep -qx '1080x1920x60cmd' "$connector/modes" 2>/dev/null; then
            panel_timing=1080x1920x60cmd
        fi
        return
    done
}

identify() {
    model=$(getprop ro.product.model) || die 2 "Device identity unavailable"
    manufacturer=$(getprop ro.product.manufacturer)
    dev=$(getprop ro.product.device)
    product=$(getprop ro.product.name)
    soc=$(getprop ro.soc.model)
    board=$(getprop ro.board.platform)
    model_ok=0; hardware_ok=0
    case "$model" in Odin3|"Odin 3"|Odin3_*) model_ok=1 ;; esac
    if [ "$model_ok" = 1 ]; then
        case "$soc/$board" in
            CQ8725S/*|SM8750/*|SM8750P/*|*/sun) hardware_ok=1 ;;
        esac
    fi
    active_panel
    label=$(printf '%s\n' "$panel" | tr '[:upper:]' '[:lower:]' | tr ' ,-' '___' 2>/dev/null)
    panel_state=mismatch
    case "$label" in
        '') panel_state=unknown ;;
        icna3520|icna3520_amoled|"$panel_key"|mdss_dsi_"$panel_key"|qcom_mdss_dsi_"$panel_key") panel_state=match ;;
        icna3520_amol) if [ "$panel_source" = DSI-1/edid ]; then panel_state=match; fi ;;
    esac
    if [ "$panel_source" = DSI-1/edid ] && [ "$panel_state" = match ] && [ -z "$panel_timing" ]; then
        panel_state=unknown
    fi
}

require_target() {
    identify
    [ "$hardware_ok" = 1 ] || die 2 "Unexpected device/SoC: $model ($dev) / $soc ($board)"
    case "$panel_state/$force" in
        match/*|unknown/--force) return ;;
        unknown/*) die 2 "Could not confirm the icna3520 AMOLED panel. Verify the panel before using --force." ;;
        *) die 2 "Unexpected primary panel: $panel" ;;
    esac
}

boot_id() {
    cat /proc/sys/kernel/random/boot_id 2>/dev/null
}

profile_activation() {
    [ -r "$state_dir/activation" ] || return
    IFS=' ' read -r marked_hash marked_boot < "$state_dir/activation" || return
    boot=$(boot_id) && [ -n "$boot" ] && [ -n "$marked_boot" ] || return
    actual=$(digest "$target" 2>/dev/null) && [ "$actual" = "$marked_hash" ] || return
    if [ "$marked_boot" = "$boot" ]; then printf pending; else printf rebooted; fi
}

probe() {
    identify
    printf 'MODEL=%s\nMANUFACTURER=%s\nDEVICE=%s\nPRODUCT=%s\nSOC=%s\nBOARD=%s\nBUILD=%s\n' \
        "$model" "$manufacturer" "$dev" "$product" "$soc" "$board" "$(getprop ro.build.display.id)"
    printf 'PANEL=%s\nPANEL_SOURCE=%s\nPANEL_TIMING=%s\nPANEL_STATE=%s\n' "$panel" "$panel_source" "$panel_timing" "$panel_state"
    printf 'MODEL_OK=%s\nHARDWARE_OK=%s\nSYSMODE=%s\n' "$model_ok" "$hardware_ok" "$(settings get system display_color_mode 2>/dev/null)"
    printf 'ACTIVATION=%s\n' "$(profile_activation)"
    sum=$(md5sum "$target" 2>/dev/null) || sum=''
    root_tool=none
    if command -v su >/dev/null 2>&1; then root_tool=su; fi
    ot_pkg=$(pm path de.langerhans.odintools 2>/dev/null | head -n 1)
    oc_pkg=$(pm path com.panghu.Odinthor 2>/dev/null | head -n 1)
    oc_sat=$(settings get secure odin_console_saturation_state 2>/dev/null)
    if [ -z "$oc_sat" ] || [ "$oc_sat" = null ]; then
        oc_sat=$(settings get secure rp_toolbox_saturation_state 2>/dev/null)
    fi
    oc_qdcm=0
    if [ -e "$display_dir/odin3-display-state-v2" ]; then oc_qdcm=1; fi
    printf 'DATA_MD5=%s\nROOTTOOL=%s\n' "${sum%% *}" "$root_tool"
    printf 'ODINTOOLS_PKG=%s\n' "$ot_pkg"
    printf 'ODINCONSOLE_PKG=%s\n' "$oc_pkg"
    printf 'ODINCONSOLE_SAT=%s\n' "$oc_sat"
    printf 'ODINCONSOLE_QDCM=%s\n' "$oc_qdcm"
    printf 'BOOT_COUNT=%s\n' "$(settings get global boot_count 2>/dev/null)"
    printf 'CUST_COLORTEMP=%s\n' "$(settings get secure customer_display_color_temperature 2>/dev/null)"
    printf 'SPRD_COORD=%s\n' "$(settings get system sprd_display_color_temperature_point_coordinate 2>/dev/null)"
    printf 'NIGHT_DISPLAY=%s\n' "$(settings get secure night_display_activated 2>/dev/null)"
    printf 'REDUCE_BRIGHT=%s\n' "$(settings get secure reduce_bright_colors_activated 2>/dev/null)"
    printf 'DALTONIZER=%s\n' "$(settings get secure accessibility_display_daltonizer_enabled 2>/dev/null)"
    printf 'INVERSION=%s\n' "$(settings get secure accessibility_display_inversion_enabled 2>/dev/null)"
    printf 'SELINUX_ENFORCE_SETTING=%s\n' "$(settings get system enforce_switch_selinux 2>/dev/null)"
    printf 'SELINUX_MODE=%s\n' "$(getenforce 2>/dev/null)"
    printf 'SF_SAT_PROP=%s\n' "$(getprop persist.sys.sf.color_saturation 2>/dev/null)"
    printf -- '---SF---\n'
    dumpsys SurfaceFlinger 2>/dev/null | awk '
        /DisplayColorSetting:|Current color mode:|ColorMode::|Current Color Mode:|mode: [0-9]+ RIs/ { print; next }
        /colorTransformMatrix=/ {
            line=$0
            if (index(line,"]]")==0 && getline nextline > 0) line=line nextline
            print line
        }
    ' | head -n 28
}

clean_interference() {
    settings put secure customer_display_color_temperature -1 >/dev/null 2>&1 || die 4 "Cannot reset AYN custom color temperature"
    settings delete system sprd_display_color_temperature_point_coordinate >/dev/null 2>&1 || :
    settings put secure night_display_activated 0 >/dev/null 2>&1 || :
    settings put secure reduce_bright_colors_activated 0 >/dev/null 2>&1 || :
    settings put secure accessibility_display_daltonizer_enabled 0 >/dev/null 2>&1 || :
    settings put secure accessibility_display_inversion_enabled 0 >/dev/null 2>&1 || :
    # If running as root (e.g. OdinSettings Run Script), also clear active SurfaceFlinger 1022 override for current session.
    cur_mode=$(settings get system display_color_mode 2>/dev/null)
    if [ "$(id -u)" = 0 ]; then
        if [ "$cur_mode" = 1 ]; then
            service call SurfaceFlinger 1022 f 1.1 >/dev/null 2>&1 || :
        else
            service call SurfaceFlinger 1022 f 1.0 >/dev/null 2>&1 || :
        fi
    fi
    printf '%s\n' "System color interference settings reset (custom color temp, night display, extra dim, daltonizer, inversion)."
    if pm path de.langerhans.odintools >/dev/null 2>&1; then
        printf '%s\n' "NOTE: OdinTools is installed. Ensure OdinTools -> Display -> Saturation is set to 1.0 so BootReceiver will not overwrite it on reboot."
    fi
    if pm path com.panghu.Odinthor >/dev/null 2>&1; then
        printf '%s\n' "NOTE: Odin Console is installed. Avoid using its Color/Calibration module so it does not overwrite QDCM or SurfaceFlinger 1022 on reboot."
    fi
}

setting() {
    previous=$(settings get system display_color_mode) || return 1
    printf '%s\n' "$previous" | grep -Eq '^(null|-?[0-9]+)$' || return 1
    printf '%s\n' "$previous"
}
set_checked() {
    if [ "$1" = null ]; then
        settings delete system display_color_mode >/dev/null || return 1
    else
        settings put system display_color_mode "$1" || return 1
    fi
    observed=$(setting) && [ "$observed" = "$1" ]
}
target_hash() {
    [ ! -L "$target" ] || return 1
    if [ -f "$target" ]; then digest "$target"
    elif [ ! -e "$target" ]; then printf '%s\n' '-'
    else return 1; fi
}
is_hash_or_empty() { printf '%s\n' "$1" | grep -Eq '^(-|[0-9a-f]{64})$'; }
save_record() {
    printf '%s %s %s %s\n' "$base" "$base_mode" "$1" "$2" > "$state_dir/record.next" &&
        mv -f "$state_dir/record.next" "$record" || die 73 "Cannot save installation record"
}
read_record() {
    [ -r "$record" ] || die 73 "Installation record requires elevated permissions"
    IFS=' ' read -r base base_mode old pending extra < "$record" || die 3 "Unreadable installation record"
    [ -z "$extra" ] && is_hash_or_empty "$base" && is_hash_or_empty "$old" &&
        is_hash_or_empty "$pending" && printf '%s\n' "$base_mode" | grep -Eq '^(null|-?[0-9]+)$' ||
        die 3 "Damaged installation record"
    if [ "$current" != "$old" ] && [ "$current" != "$pending" ]; then
        die 3 "The active file changed outside this tool. It was preserved."
    fi
    if [ "$base" != '-' ]; then
        [ -r "$original" ] || die 73 "Original backup requires elevated permissions"
        backup_hash=$(digest "$original") && [ "$backup_hash" = "$base" ] || die 3 "Original backup is missing or damaged"
    fi
}
new_stage() {
    stage=$(mktemp "$display_dir/.odin3-stage.XXXXXX") || die 73 "Cannot stage in the display directory (check SELinux Enforcing)"
}
copy_original() {
    cp -p "$1" "$2" && copied=$(digest "$2") && [ "$copied" = "$base" ] &&
        [ "$(stat -c '%u:%g:%a' "$1")" = "$(stat -c '%u:%g:%a' "$2")" ] ||
        die 73 "Could not preserve the original calibration file or its permissions"
    source_label=$(ls -Zd "$1") || die 73 "Cannot read original file label"
    dest_label=$(ls -Zd "$2") || die 73 "Cannot read backup file label"
    if [ "${source_label%% *}" != "${dest_label%% *}" ]; then
        chcon "${source_label%% *}" "$2" || die 73 "Cannot preserve original SELinux label"
    fi
}
install_profile() {
    [ -f "$src" ] || die 3 "Calibration profile not found: $src"
    before=$(digest "$src") || die 3 "Cannot read input profile"
    [ -z "$expected" ] || [ "$before" = "$expected" ] || die 3 "Transfer SHA-256 mismatch; active file preserved"
    new_stage
    cp "$src" "$stage" || die 73 "Cannot copy staged profile"
    want=$(digest "$stage") && [ "$want" = "$before" ] || die 3 "Staged profile checksum mismatch"
    bundled_profile "$want" || validate_profile "$stage" || die 3 "Staged profile failed V3 validation"
    chmod 0644 "$stage" || die 73 "Cannot set profile permissions"
    if [ "$(id -u)" = 0 ]; then
        chown system:graphics "$stage" && chcon u:object_r:vendor_display_vendor_data_file:s0 "$stage" ||
            die 3 "Could not apply display ownership or SELinux label"
    fi
    if [ -f "$record" ]; then
        read_record
    else
        base_mode=$(setting) || die 3 "Cannot capture original display mode"
        base=$current
        if bundled_profile "$base"; then base='-'; fi
        if [ "$base" != '-' ]; then
            copy_original "$target" "$state_dir/original.next"
            mv -f "$state_dir/original.next" "$original" || die 73 "Cannot save original backup"
        fi
    fi
    save_record "$current" "$want"
    boot=$(boot_id) || boot=''
    printf '%s %s\n' "$want" "$boot" > "$state_dir/activation.next" &&
        mv -f "$state_dir/activation.next" "$state_dir/activation" || die 73 "Cannot record the installation boot"
    if [ "$(id -u)" = 0 ]; then
        chmod 0755 "$state_dir" || die 73 "Cannot set installation state directory permissions"
        chmod 0644 "$state_dir/activation" || die 73 "Cannot set installation boot record permissions"
    fi
    mv -f "$stage" "$target" || die 73 "Could not activate staged profile"
    stage=''
    save_record "$want" "$want"
    set_checked 0 || die 4 "Profile installed, but Mode 0 could not be verified. Retry before rebooting."
    printf '%s\n' "Profile installed; SHA-256 and mode 0 verified. Reboot to activate."
}
uninstall_profile() {
    if [ -f "$record" ]; then
        read_record
    elif [ "$current" = '-' ]; then
        printf '%s\n' 'UNCHANGED: no installed profile.'
        return
    else
        if ! bundled_profile "$current"; then
            [ -n "$proof" ] && [ -f "$proof" ] || die 3 "Untracked profile preserved. Supply its exact legacy JSON to remove it."
            known=$(digest "$proof") && [ "$known" = "$current" ] && validate_profile "$proof" ||
                die 3 "Legacy JSON does not establish ownership; current profile preserved"
        fi
        base='-'; base_mode=0
    fi
    if bundled_profile "$base"; then base='-'; fi
    if [ "$base" != '-' ] && [ "$current" != "$base" ]; then
        new_stage
        copy_original "$original" "$stage"
    fi
    save_record "$current" "$base"
    if [ "$base" = '-' ]; then
        rm -f "$target" || die 73 "Cannot remove managed profile"
    elif [ -n "$stage" ]; then
        mv -f "$stage" "$target" || die 73 "Cannot restore original profile"
        stage=''
    fi
    set_checked "$base_mode" || die 4 "File restored, but previous display mode could not be verified. Retry uninstall."
    rm -f "$state_dir/activation" "$state_dir/activation.next" || die 73 "Could not clear installation boot record"
    rm -f "$record" || die 73 "Settings restored, but could not clear the installation record"
    rm -f "$original" || die 73 "Settings restored, but could not clear the saved backup"
    rmdir "$state_dir" 2>/dev/null || :
    printf '%s\n' "Previous file and display mode restored. Reboot to activate."
}

op=${1:-status}
shift || :
src=''; proof=''; expected=''; force=''; mode=''
case "$op" in
    validate) [ "$#" = 1 ] || die 1 "Usage: validate profile.json"; validate_profile "$1"; exit $? ;;
    probe) probe; exit $? ;;
    clean-interference) clean_interference; exit $? ;;
    status)
        details=$(probe) || exit $?
        printf '%s\n' "$details" | awk '
            /^MODEL=/{m=substr($0,7)} /^DEVICE=/{d=substr($0,8)} /^SOC=/{s=substr($0,5)}
            /^PANEL=/{p=substr($0,7)} /^DATA_MD5=/{h=substr($0,10)} /^SYSMODE=/{v=substr($0,9)}
            /^ACTIVATION=/{activation=substr($0,12)}
            /^PANEL_STATE=/{ps=substr($0,13)} /^PANEL_SOURCE=/{src=substr($0,14)} /^PANEL_TIMING=/{t=substr($0,14)}
            /^HARDWARE_OK=/{hw=substr($0,13)}
            /^ODINTOOLS_PKG=/{ot=substr($0,15)} /^CUST_COLORTEMP=/{ct=substr($0,16)}
            /^NIGHT_DISPLAY=/{nd=substr($0,15)} /^REDUCE_BRIGHT=/{rb=substr($0,15)}
            /^DALTONIZER=/{dz=substr($0,12)} /^INVERSION=/{iv=substr($0,11)}
            /^SELINUX_ENFORCE_SETTING=/{se=substr($0,25)} /^SELINUX_MODE=/{sm=substr($0,14)}
            /^---SF---$/{
                printf "Device: %s (%s, SoC=%s)\nPanel: %s (%s)\nPanel source: %s %s\nTarget match: %s\nJSON: %s\nSysMode: %s\n",
                    m,d,s,(p?p:"unknown"),ps,(src?src:"unknown"),t,(hw==1 && ps=="match"?"yes":"no"),(h?"INSTALLED (" h ")":"NOT INSTALLED"),v
                printf "SELinux: %s (enforce_switch=%s)\n", (sm?sm:"unknown"), (se?se:"0")
                printf "Interference: OdinTools=%s, CustColorTemp=%s, Night=%s, ExtraDim=%s, Daltonizer=%s, Invert=%s\n",
                    (ot?"installed":"none"), (ct?ct:"off"), (nd?nd:"0"), (rb?rb:"0"), (dz?dz:"0"), (iv?iv:"0")
                next
            }
            /DisplayColorSetting:|Current color mode:|ColorMode::|Current Color Mode:|colorTransformMatrix=/{print}
            END{if(h) printf "Activation: %s\n",(activation?activation:"unconfirmed")}'
        exit $? ;;
    install) src="/sdcard/Download/$panel_file"; case "${1:-}" in ''|--*) ;; *) src=$1; shift ;; esac ;;
    uninstall) case "${1:-}" in ''|--*) ;; *) proof=$1; shift ;; esac ;;
    mode) mode=${1:-}; case "$mode" in 0|1|3|256|257|258|259|260) shift ;; *) die 1 "Usage: mode 0|1|3|256|257|258|259|260" ;; esac ;;
    *) die 1 "Usage: status | probe | clean-interference | install [profile.json] | mode 0|1|3|256|257|258|259|260 | uninstall [legacy.json]" ;;
esac
while [ "$#" -gt 0 ]; do
    case "$1" in
        --force) force=--force; shift ;;
        --sha256) [ "$op" = install ] && [ "$#" -ge 2 ] || die 1 "Missing transfer checksum"; expected=$2; shift 2 ;;
        *) die 1 "Unknown argument: $1" ;;
    esac
done
require_target
[ -r "$display_dir" ] && [ -x "$display_dir" ] || die 73 "Display directory is inaccessible (check SELinux Enforcing)"
(
    command -v flock >/dev/null 2>&1 || die 6 "File locking (flock) is unavailable on this device"
    attempts=0
    while ! lock_error=$(LC_ALL=C flock -nx 9 2>&1); do
        case "$lock_error" in
            *"Permission denied"*|*"Operation not permitted"*) die 73 "Cannot access the calibration lock: $lock_error" ;;
            ''|*"temporarily unavailable"*|*"would block"*) ;;
            *) die 6 "Cannot acquire the calibration lock: $lock_error" ;;
        esac
        [ "$attempts" -lt 2 ] || die 5 "Another calibration operation is still running. Wait, then refresh."
        attempts=$((attempts + 1))
        sleep 1
    done
    stage=''
    new_state=0
    cleanup() {
        if [ -n "$stage" ]; then rm -f "$stage"; fi
        if [ "$new_state" = 1 ]; then rmdir "$state_dir" 2>/dev/null || :; fi
    }
    trap cleanup 0
    trap 'exit 1' HUP INT TERM
    if [ "$op" = mode ]; then
        set_checked "$mode" || die 4 "Could not verify display mode $mode"
        printf 'Display mode %s verified.\n' "$mode"
        exit 0
    fi
    current=$(target_hash) || die 73 "Cannot inspect the current display calibration"
    if [ "$op" = uninstall ] && [ "$current" = '-' ] && [ ! -e "$state_dir" ]; then
        printf '%s\n' 'UNCHANGED: no installed profile.'
        exit 0
    fi
    if [ ! -e "$state_dir" ]; then new_state=1; fi
    [ ! -L "$state_dir" ] && mkdir -p "$state_dir" && [ -x "$state_dir" ] ||
        die 73 "Cannot access installation state"
    if [ "$op" = install ]; then install_profile; else uninstall_profile; fi
) 9<"$display_dir"
