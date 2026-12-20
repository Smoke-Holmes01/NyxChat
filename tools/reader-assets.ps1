$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot/..
$packages = @{
  'katex-0.19.1' = 'jG8uKntjSEcm2EpQOh0XturpPuuC9r3Sq5HLHdsFdWZT27E672SF19QEi+of0/YeOy15lDgRhKvr5614uRrEfA=='
  'mermaid-13.0.0' = '0Uk8PJOpT+swi1Pl+tuja0rpeBFNpC8KXNQwFqyBvggxR3ywmM6fA4JJDSJCTjFvPHSjlly7dsuedjHZR4GGIQ=='
  'marked-18.4.2' = 'EHujIgGWudiac7qfNcbxZNaxyQej0dGsZhcxGzbnO4HeqaAntrvOnVE5RGrDRMMLjnmooblSINei/xD05Ma0wQ=='
  'dompurify-3.5.1' = '9fRTM0QJhaSDzR2y4Ym59AW3J3wvNIsQrFQmDilCsExEA/Daks2t5UXh75tE38PB7v8S2/3+JP1UT89Zo9YvEg=='
}
$assets = 'app/src/main/assets/reader'
New-Item -ItemType Directory -Force build/reader | Out-Null
foreach ($package in $packages.Keys) {
    $file = "build/reader/$package.tgz"
    $name, $version = $package.Split('-')
    if (-not (Test-Path -LiteralPath $file)) {
        npm.cmd pack --ignore-scripts --registry=https://registry.npmjs.org --pack-destination build/reader --silent "$name@$version"
        if ($LASTEXITCODE) { throw "Download failed for $package" }
    }
    $content = [IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $file))
    if ([Convert]::ToBase64String([System.Security.Cryptography.SHA512]::Create().ComputeHash($content)) -cne $packages[$package]) {
        throw "Checksum failed for $package"
    }
    $files = switch ($name) {
        katex { 'dist/katex.min.js', 'dist/katex.min.css', 'dist/fonts/*.woff2' }
        mermaid { 'dist/mermaid.min.js' }
        marked { 'lib/marked.umd.js' }
        dompurify { 'dist/purify.min.js', 'LICENSE-MPL' }
    }
    $entries = @('package/LICENSE') + @($files | ForEach-Object { "package/$_" })
    New-Item -ItemType Directory -Force "$assets/$name" | Out-Null
    tar -xf $file -C "$assets/$name" --strip-components 1 @entries
    if ($LASTEXITCODE) { throw "Extract failed for $package" }
}
