#!/usr/bin/env python3
"""Minimal, reversible brand overlay applied to an upstream v2rayNG source checkout.

The namespace stays com.v2ray.ang: Android/Kotlin R and BuildConfig references depend
on it. Only applicationId changes, so KurdVPN can coexist with official v2rayNG.
No VPN engine code is replaced or bypassed.
"""
from __future__ import annotations
import argparse
import re
from pathlib import Path
from PIL import Image

APP_ID = 'com.kurdvpn.android'
BRAND = 'KurdVPN'

def transform_gradle(text: str) -> str:
    if 'namespace = "com.v2ray.ang"' not in text:
        raise RuntimeError('Unsupported upstream Gradle: expected namespace not found')
    pat = re.compile(r'(?m)^(\s*applicationId\s*=\s*)"com\.v2ray\.ang"\s*$')
    text, count = pat.subn(lambda m: m.group(1) + '"'+APP_ID+'"', text)
    if count != 1:
        raise RuntimeError(f'Expected one applicationId, found {count}')
    if 'ndkVersion =' not in text:
        text, n = re.subn(r'(?m)^android \{\s*$', 'android {\n    ndkVersion = "30.0.16248370"', text, count=1)
        if n != 1: raise RuntimeError('Unexpected Gradle android block')
    text = text.replace('"v2rayNG_${variant.versionName}', '"KurdVPN_${variant.versionName}')
    if 'KurdVPN_${variant.versionName}' not in text:
        raise RuntimeError('No recognized APK naming scheme in Gradle file')
    return text

def replace_label(text: str) -> tuple[str,int]:
    regex = re.compile(r'(<string\s+name="app_name"[^>]*>)(.*?)(</string>)', re.DOTALL)
    return regex.subn(lambda m: m.group(1)+BRAND+m.group(3), text)

def patch_project(project: Path, icon: Path) -> dict:
    if not project.is_dir(): raise RuntimeError('Missing V2rayNG Android project')
    gradle = project/'app/build.gradle.kts'
    strings = project/'app/src/main/res/values/strings.xml'
    if not gradle.is_file() or not strings.is_file():
        raise RuntimeError('Upstream project structure changed: missing build.gradle.kts or strings.xml')
    updated = transform_gradle(gradle.read_text(encoding='utf8'))
    updated_string, n = replace_label(strings.read_text(encoding='utf8'))
    if n != 1: raise RuntimeError(f'Expected one app_name string, got {n}')
    gradle.write_text(updated, encoding='utf8')
    strings.write_text(updated_string, encoding='utf8')
    modified_labels=[strings.name]
    # Keep app label consistent across localized resource files.
    res = project/'app/src/main/res'
    for x in res.glob('values-*/strings.xml'):
        txt = x.read_text(encoding='utf8')
        renamed, changed=replace_label(txt)
        if changed:
            x.write_text(renamed,encoding='utf8'); modified_labels.append(str(x.relative_to(res)))
    if not icon.is_file(): raise RuntimeError('Brand icon file missing')
    base=Image.open(icon).convert('RGBA')
    icon_sizes={'mdpi':48,'hdpi':72,'xhdpi':96,'xxhdpi':144,'xxxhdpi':192}
    for density,sz in icon_sizes.items():
        target=res/f'mipmap-{density}'
        target.mkdir(exist_ok=True,parents=True)
        base.resize((sz,sz),Image.Resampling.LANCZOS).save(target/'ic_launcher.png')
        base.resize((sz,sz),Image.Resampling.LANCZOS).save(target/'ic_launcher_round.png')
    # Adaptive launcher: unlike PNG mipmaps it can hide the icon on Android 8+.
    # Use a large, centered artwork with a safe zone for masks.
    fg=res/'drawable-nodpi/kurdvpn_foreground.png'
    fg.parent.mkdir(parents=True,exist_ok=True)
    from PIL import Image as PILImage
    canvas=PILImage.new('RGBA',(432,432),(0,0,0,0))
    logo=base.resize((276,276),Image.Resampling.LANCZOS)
    canvas.alpha_composite(logo,(78,78))
    canvas.save(fg)
    adaptive=[]
    for sub in ('mipmap-anydpi-v26','mipmap-anydpi'):
        folder=res/sub
        if not folder.exists():continue
        for file in folder.glob('ic_launcher*.xml'):
            contents=file.read_text(encoding='utf8')
            if '<adaptive-icon' not in contents:continue
            # Swap only foreground. Keep original background and monochrome settings.
            changed,n=re.subn(r'(<foreground\s+android:drawable=")@[^\"]+("\s*/>)',
                              r'\1@drawable/kurdvpn_foreground\2',contents)
            if n:
                file.write_text(changed,encoding='utf8');adaptive.append(str(file.relative_to(res)))
    return {'application_id':APP_ID,'app_label':BRAND,'localized_labels':modified_labels,'adaptive_icons':adaptive,'icon_variants':len(icon_sizes)}

def main():
    p=argparse.ArgumentParser();p.add_argument('--project',required=True,type=Path);p.add_argument('--icon',required=True,type=Path)
    a=p.parse_args();print(patch_project(a.project,a.icon))

if __name__ == '__main__': main()
