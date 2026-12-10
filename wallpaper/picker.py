"""Runs the Windows file picker in its own UI thread/process."""
import json
import tkinter as tk
from tkinter import filedialog

window = tk.Tk()
window.withdraw()
window.attributes("-topmost", True)
path = filedialog.askopenfilename(title="选择要导入 LX04 的视频或图片", filetypes=[
    ("壁纸媒体", "*.mp4 *.webm *.mkv *.mov *.avi *.m4v *.gif *.jpg *.jpeg *.png *.webp *.bmp"),
    ("所有文件", "*.*")])
window.destroy()
print(json.dumps({"path": path}, ensure_ascii=True))
