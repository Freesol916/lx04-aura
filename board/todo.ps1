#!/usr/bin/env pwsh
# LX04 天气日程立牌 · 待办快捷工具
# 用法：
#   .\todo.ps1 list
#   .\todo.ps1 add "交实验室周报" -Tag 工作
#   .\todo.ps1 done 1        （按列表序号）
#   .\todo.ps1 undo t20261208235600
#   .\todo.ps1 rm 2
#   .\todo.ps1 clear
#
# 说明：桥接最多推送前 6 条；text ≤ 40 字，tag ≤ 8 字，id 仅允许字母数字下划线短横线（≤24）。

param(
    [Parameter(Position = 0)]
    [ValidateSet('list', 'add', 'done', 'undo', 'rm', 'clear')]
    [string]$Action = 'list',

    [Parameter(Position = 1)]
    [string]$Target,

    [string]$Tag = '待办'
)

$ErrorActionPreference = 'Stop'
$todosPath = Join-Path $PSScriptRoot 'todos.json'
$maxItems = 6

function Read-Todos {
    if (-not (Test-Path $todosPath)) { return @() }
    $raw = Get-Content $todosPath -Raw -Encoding UTF8
    if ([string]::IsNullOrWhiteSpace($raw)) { return @() }
    $data = $raw | ConvertFrom-Json
    if ($null -eq $data) { return @() }
    return @($data)
}

function Save-Todos($items) {
    $json = if (@($items).Count -eq 0) { '[]' } else { ConvertTo-Json -InputObject @($items) -Depth 4 }
    $tmp = "$todosPath.tmp"
    Set-Content -Path $tmp -Value $json -Encoding UTF8 -NoNewline
    Move-Item -Path $tmp -Destination $todosPath -Force
}

function Resolve-Index([string]$key, $items) {
    if ($key -match '^\d+$') {
        $idx = [int]$key - 1
        if ($idx -lt 0 -or $idx -ge @($items).Count) { throw "序号 $key 超出范围（共 $(@($items).Count) 条）" }
        return $idx
    }
    for ($i = 0; $i -lt @($items).Count; $i++) {
        if ($items[$i].id -eq $key) { return $i }
    }
    throw "找不到待办 id=$key"
}

$items = Read-Todos

switch ($Action) {
    'list' {
        if (@($items).Count -eq 0) { '（暂无待办）'; break }
        $i = 1
        foreach ($it in $items) {
            $mark = if ($it.done) { '[x]' } else { '[ ]' }
            '{0}. {1} {2}  <{3}>  id={4}' -f $i, $mark, $it.text, $it.tag, $it.id
            $i++
        }
        if (@($items).Count -gt $maxItems) { "注意：共 $(@($items).Count) 条，立牌只显示前 $maxItems 条" }
    }

    'add' {
        if ([string]::IsNullOrWhiteSpace($Target)) { throw '用法：.\todo.ps1 add "待办内容" -Tag 分类' }
        if ($Target.Length -gt 40) { throw "内容 $($Target.Length) 字，超过 40 字上限，请精简" }
        if ($Tag.Length -gt 8) { throw "分类 $($Tag.Length) 字，超过 8 字上限" }
        $id = 't' + (Get-Date).ToString('yyyyMMddHHmmss') + (Get-Random -Minimum 10 -Maximum 99)
        $items = @($items) + [pscustomobject]@{ id = $id; text = $Target.Trim(); done = $false; tag = $Tag.Trim() }
        if ($items.Count -gt $maxItems) { "提醒：现有 $($items.Count) 条，超过 $maxItems 条后立牌只显示前 $maxItems 条" }
    }

    'done' { $idx = Resolve-Index $Target $items; $items[$idx].done = $true }
    'undo' { $idx = Resolve-Index $Target $items; $items[$idx].done = $false }
    'rm' { $idx = Resolve-Index $Target $items; $items = @($items | Where-Object { $_ -ne $items[$idx] }) }
    'clear' { $items = @() }
}

if ($Action -ne 'list') {
    Save-Todos $items
    "已保存，桥接会在 1~2 秒内推送到音箱。"
    '当前待办：'
    if (@($items).Count -eq 0) { '（暂无待办）' } else {
        $i = 1
        foreach ($it in $items) {
            $mark = if ($it.done) { '[x]' } else { '[ ]' }
            '{0}. {1} {2}  <{3}>' -f $i, $mark, $it.text, $it.tag
            $i++
        }
    }
}
