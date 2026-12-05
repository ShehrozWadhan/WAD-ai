#!/usr/bin/env python3
"""Apply WAD to a real Iris checkout. Existing checkout must be clean."""
import argparse, pathlib, re, shutil, subprocess, sys
HERE=pathlib.Path(__file__).resolve().parent
p=argparse.ArgumentParser(); p.add_argument('destination',nargs='?',default='iris_android'); p.add_argument('--ref',default='master'); args=p.parse_args()
root=pathlib.Path(args.destination).resolve()
def git(*cmd): return subprocess.check_output(['git','-C',str(root),*cmd],text=True).strip()
if not root.exists():
    subprocess.run(['git','clone','--branch',args.ref,'https://github.com/nerve-sparks/iris_android.git',str(root)],check=True)
if git('status','--porcelain'): sys.exit('Use a clean Iris checkout; no files have been overwritten.')
base=git('rev-parse','HEAD')
app=root/'app/src/main'; code=app/'java/com/nervesparks/iris'; vm=code/'MainViewModel.kt'
required=[vm,code/'MainActivity.kt',code/'ChatScreen.kt',root/'llama/src/main/java/android/llama/cpp/LLamaAndroid.kt',root/'llama/src/main/cpp/CMakeLists.txt',root/'LICENSE']
for item in required:
    if not item.is_file(): sys.exit(f'Unexpected Iris layout: {item}')
def once(text,pattern,replacement,description):
    value,n=re.subn(pattern,replacement,text,count=1,flags=re.M|re.S)
    if n!=1: raise SystemExit(f'Upstream changed: {description}. Review manually before building.')
    return value
# Calculate edits before copying; fail rather than silently applying a broken patch.
s=vm.read_text()
s=once(s,r'if\s*\(first\)\s*\{\s*addMessage\("system",\s*"[^"\n]*"\)\s*addMessage\("user",\s*"Hi"\)\s*addMessage\("assistant",\s*"How may I help You\?"\)\s*first\s*=\s*false\s*\}', 'if (first) { first = false }','Iris synthetic greeting')
s=once(s,r'(?m)^([ \t]*)fun clear\(\)\s*\{',r'\1fun wadRestore(saved: List<Map<String, String>>) {\n        messages = saved\n        first = saved.isEmpty()\n    }\n\n\1fun clear() {','Iris conversation state')
s=once(s,r'fun send\(\)\s*\{','fun send() {\n        if (getIsSending()) return','Iris send guard')
# No network-facing legacy UI is reachable from the replacement activity.
manifest=app/'AndroidManifest.xml'; m=manifest.read_text()
m=re.sub(r'\s*<uses-permission\s+android:name="android.permission.RECORD_AUDIO"\s*/>','',m)
m=m.replace('android:allowBackup="true"','android:allowBackup="false"').replace('android:icon="@drawable/logo"','android:icon="@drawable/wad_icon"').replace('android:roundIcon="@drawable/logo"','android:roundIcon="@drawable/wad_icon"').replace('#00FF00','#171716').replace('android:label="@string/app_name"','android:label="WAD"')
# Remove nonstandard window background attributes from manifest; theme handles it.
m=re.sub(r'\s+android:window(?:SplashScreenBackground|Background)="[^"]*"','',m)
m=m.replace('android:allowBackup="false"','android:allowBackup="false" android:usesCleartextTraffic="false"')
app_gradle=root/'app/build.gradle.kts'; ag=app_gradle.read_text()
ag=once(ag,r'applicationId\s*=\s*"com\.nervesparks\.iris"','applicationId = "com.wad.local"','application ID')
ag=once(ag,r'ndkVersion\s*=\s*"[^"]+"','ndkVersion = "28.2.13676358"','app NDK version')
ag=once(ag,r'(defaultConfig\s*\{)',r'\1\n        ndk { abiFilters += listOf("arm64-v8a") }','ABI configuration')
lg=root/'llama/build.gradle.kts'; l=lg.read_text()
l=once(l,r'(android\s*\{)',r'\1\n    ndkVersion = "28.2.13676358"','library NDK version')
l=once(l,r'(defaultConfig\s*\{)',r'\1\n        ndk { abiFilters += listOf("arm64-v8a") }','library ABI')
l=l.replace('arguments += "-DLLAMA_BUILD_COMMON=ON"','arguments += "-DLLAMA_BUILD_COMMON=OFF"')
l=once(l,r'(dependencies\s*\{)',r'\1\n    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")','coroutine dependency')
settings=root/'settings.gradle.kts'; st=settings.read_text(); st=re.sub(r'rootProject.name\s*=\s*"[^"]+"','rootProject.name = "WAD"',st)
for f,val in [(vm,s),(manifest,m),(app_gradle,ag),(lg,l),(settings,st)]: f.write_text(val)
shutil.copytree(HERE/'overlay',root,dirs_exist_ok=True)
for f in (app/'res').glob('values*/strings.xml'):
    t=f.read_text(); t=re.sub(r'(<string\s+name="app_name"[^>]*>).*?(</string>)',r'\1WAD\2',t,flags=re.S); f.write_text(t)
# Original source and Apache license remain in place. Package the upstream license with the app.
assets=app/'assets'; assets.mkdir(exist_ok=True)
shutil.copy2(root/'LICENSE',assets/'IRIS-LICENSE.txt')
(assets/'WAD-NOTICE.txt').write_text('WAD is a modified edition of Iris Android by NerveSparks.\nUpstream: https://github.com/nerve-sparks/iris_android\nSource revision: '+base+'\nOriginal license: Apache-2.0. Modifications: WAD branding, Compose UI, model setup, inference adapter.\nllama.cpp is MIT-licensed; Qwen model is distributed separately.\n')
(root/'WAD-UPSTREAM.txt').write_text(base+'\n')
print(f'WAD overlay applied to Iris revision {base}. Build with ./gradlew :app:assembleDebug')
