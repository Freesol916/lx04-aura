On Error Resume Next
Dim sh, cmd
Set sh = CreateObject("WScript.Shell")
cmd = Chr(34) & "C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe" & Chr(34) & _
      " -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File " & Chr(34) & _
      "C:\lx04\diy\monitor\Start-LX04Monitor.ps1" & Chr(34)
sh.Run cmd, 0, False
