"""Optional local file picker and drop target for the batch converter."""
from pathlib import Path
import shutil
import subprocess
import sys
from tkinter import Button, Label, StringVar, filedialog, messagebox, OptionMenu

from tkinterdnd2 import DND_FILES, TkinterDnD


def main():
    root = Path(sys.argv[1])
    inbox = root / "PDF"
    inbox.mkdir(parents=True, exist_ok=True)
    window = TkinterDnD.Tk()
    window.title("OpenDataLoader · PDF → Markdown")
    mode = StringVar(value="smart")
    status = StringVar(value=str(inbox))
    process = None

    def add(files):
        count = 0
        for file in files:
            source = Path(file)
            if not source.is_file() or source.suffix.lower() != ".pdf":
                continue
            try:
                with source.open("rb") as src, (inbox / source.name).open("xb") as dest:
                    shutil.copyfileobj(src, dest)
                count += 1
            except FileExistsError:
                messagebox.showwarning("Đã có tên sách", source.name)
            except OSError as exc:
                messagebox.showerror("Lỗi chép sách", str(exc))
        status.set(f"Đã thêm {count} sách vào {inbox}")

    def poll():
        if process.poll() is None:
            window.after(500, poll)
            return
        start.config(state="normal")
        status.set(str(root / ("LOGS/conversion.log" if process.returncode else "MARKDOWN")))

    def run():
        nonlocal process
        start.config(state="disabled")
        status.set("Đang chuyển sách… Xem tiến độ trong Terminal.")
        process = subprocess.Popen([sys.executable, "-X", "utf8", str(Path(__file__).with_name("convert_books.py")),
                                    "--root", str(root), "--mode", mode.get()])
        poll()

    drop = Label(window, text="Kéo PDF vào đây", padx=110, pady=50, relief="groove")
    drop.pack(padx=24, pady=18)
    drop.drop_target_register(DND_FILES)
    drop.dnd_bind("<<Drop>>", lambda e: add(window.tk.splitlist(e.data)))
    Button(window, text="Chọn PDF", command=lambda: add(filedialog.askopenfilenames())).pack()
    OptionMenu(window, mode, "smart", "text", "full").pack()
    start = Button(window, text="Chuyển cả thư mục PDF", command=run)
    start.pack()
    Label(window, textvariable=status, wraplength=430).pack(padx=15, pady=20)
    window.mainloop()


if __name__ == "__main__":
    main()
