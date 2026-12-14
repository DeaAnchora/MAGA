param([string]$Sdk = $(
    if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME)) { $env:ANDROID_SDK_ROOT }
    else { $env:ANDROID_HOME }
))
$ErrorActionPreference='Stop'
if ([string]::IsNullOrWhiteSpace($Sdk)) {
    throw 'Android SDK not specified. Pass -Sdk or set ANDROID_HOME or ANDROID_SDK_ROOT.'
}
if (!(Test-Path -LiteralPath $Sdk -PathType Container)) {
    throw "Android SDK directory not found: $Sdk"
}
$Sdk = (Get-Item -LiteralPath $Sdk).FullName
$ndk="$Sdk\ndk\27.3.13750724"
$tools="$ndk\toolchains\llvm\prebuilt\windows-x86_64\bin"
$cm="$Sdk\cmake\3.22.1\bin"
$build="$PSScriptRoot\build"
$dist=Join-Path (Split-Path $PSScriptRoot) dist
New-Item -Force -Type Directory $dist|Out-Null
& "$cm\cmake.exe" -G Ninja -S $PSScriptRoot -B $build "-DCMAKE_MAKE_PROGRAM=$cm\ninja.exe" "-DCMAKE_TOOLCHAIN_FILE=$ndk\build\cmake\android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-35 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release
if ($LASTEXITCODE) {throw 'configure'}
& "$cm\cmake.exe" --build $build
if ($LASTEXITCODE) {throw 'compile'}
$so="$build\arm64-v8a.so"
& "$tools\llvm-strip.exe" --strip-unneeded $so
if ($LASTEXITCODE) {throw 'strip'}
$exports=& "$tools\llvm-nm.exe" -D --defined-only $so
$exports
if (!($exports -match ' D zn_module$')) {throw 'missing zn_module'}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$file="$dist\MAGA-Home-HYOS-v1.1.0.zip"
if(Test-Path $file){Remove-Item $file}
$zip=[IO.Compression.ZipFile]::Open($file,'Create')
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$so,'lib/arm64-v8a.so')|Out-Null
    foreach($name in 'module.prop','customize.sh','zn_modules.txt','META-INF/com/google/android/update-binary','META-INF/com/google/android/updater-script') {
        $stream=$zip.CreateEntry($name).Open()
        try {
            $bytes=[Text.Encoding]::UTF8.GetBytes([IO.File]::ReadAllText("$PSScriptRoot\module\$name").Replace("`r",''))
            $stream.Write($bytes,0,$bytes.Length)
        } finally { $stream.Dispose() }
    }
} finally { $zip.Dispose() }
$zip=[IO.Compression.ZipFile]::OpenRead($file)
try { $zip.Entries|Format-Table FullName,Length } finally { $zip.Dispose() }
Get-FileHash $file
