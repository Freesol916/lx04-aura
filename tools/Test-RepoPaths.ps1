# 硬编码路径检查
#
# 背景：控制中心曾经把 C:\lx04\diy 写死在源码里，项目一换盘符/目录就整片失效
# （症状是 powershell 启动报「目录名称无效」）。这个脚本把这类问题挡在提交前。
#
# 用法：
#   pwsh tools/Test-RepoPaths.ps1
#   pwsh tools/Test-RepoPaths.ps1 -Fix-hint   # 只打印命中位置，退出码 1 表示有问题
#
# 规则：源码里不允许出现盘符绝对路径或用户目录绝对路径。
# 确实必须写死的（例如给用户看的说明文字），在该行后面加注释 # path-ok

param(
    [string]$Root = (Split-Path -Parent $PSScriptRoot)
)

$patterns = @(
    'C:\\lx04',
    'C:/lx04',
    '[A-Za-z]:\\Users\\[^\\]+',
    '[A-Za-z]:/Users/[^/]+',
    '/home/[a-z]+/'
)

$exts = @('.ps1', '.psm1', '.cs', '.py', '.cmd', '.bat', '.json', '.yml', '.yaml')
$selfDir = 'tools'
$hits = New-Object System.Collections.Generic.List[string]

Get-ChildItem -LiteralPath $Root -Recurse -File -ErrorAction SilentlyContinue |
    Where-Object {
        $_.FullName -notmatch '\\\.git\\' -and
        $_.FullName -notmatch '\\toolchain\\' -and
        $_.FullName -notmatch '\\bin\\' -and
        $_.FullName -notmatch '\\obj\\' -and
        $exts -contains $_.Extension.ToLower()
    } |
    ForEach-Object {
        $rel = $_.FullName.Substring($Root.Length).TrimStart('\')
        if ($rel -like "$selfDir\*") { return }
        $line = 0
        foreach ($text in [IO.File]::ReadAllLines($_.FullName)) {
            $line++
            if ($text -match '(#|//)\s*path-ok') { continue }
            foreach ($pat in $patterns) {
                if ($text -match $pat) {
                    $hits.Add(("{0}:{1}  {2}" -f $rel, $line, $text.Trim()))
                    break
                }
            }
        }
    }

if ($hits.Count -eq 0) {
    Write-Host '[OK] 没有发现硬编码绝对路径。' -ForegroundColor Green
    exit 0
}

Write-Host ('[FAIL] 发现 ' + $hits.Count + ' 处硬编码绝对路径：') -ForegroundColor Red
$hits | ForEach-Object { Write-Host ('  ' + $_) }
Write-Host ''
Write-Host '改法：用 $PSScriptRoot / Paths.DiyRoot / 相对路径代替；确实必要的加 # path-ok。'
exit 1