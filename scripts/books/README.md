# Chuyển sách PDF sang Markdown trên Windows 10 và macOS

## Chọn và kiểm tra đúng bản của fork

Gói `pip install opendataloader-pdf` trên PyPI là của upstream, **không phải**
bản KenShinNguyen/opendataloader-pdf. Các trình chạy Books sử dụng wheel đi kèm
trong môi trường Python riêng; không cài đè từ PyPI hoặc trộn tệp giữa hai bản.

1. Mở [GitHub Actions của fork](https://github.com/KenShinNguyen/opendataloader-pdf/actions/workflows/test-benchmark.yml).
   Chọn lượt chạy thành công cho **đúng commit** cần dùng, không chỉ dựa vào
   tên nhánh hoặc thời gian. Nếu chọn theo phiên bản Release, đối chiếu commit
   của tag với commit hiển thị trên lượt chạy. Kiểm tra job dành cho hệ điều hành
   của mình đã pass. Tải artifact tương ứng (`windows-books` hoặc `macos-books`).
2. Giải nén lớp ZIP do GitHub cung cấp. Với các bản có gói kiểm chứng mới,
   bên trong còn có archive của bộ Books (`WindowsBooks-<commit>.zip` hoặc
   `MacBooks-<commit>.tar.gz`) và `SHA256SUMS`. Kiểm tra SHA-256 trước khi giải
   nén archive bên trong. Ví dụ trên macOS:

   ```bash
   shasum -a 256 -c SHA256SUMS
   ```

   Trên PowerShell, chạy trong thư mục chứa archive và `SHA256SUMS`:

   ```powershell
   $archives = @(Get-ChildItem -File -Filter 'WindowsBooks-*.zip')
   if ($archives.Count -ne 1) { throw 'Expected exactly one Books archive' }
   $parts = (Get-Content .\SHA256SUMS -Raw).Trim() -split '\s+', 2
   if ($parts.Count -ne 2 -or $parts[1].TrimStart('*') -ne $archives[0].Name -or
       $parts[0] -notmatch '^[0-9a-fA-F]{64}$' -or
       (Get-FileHash $archives[0].FullName -Algorithm SHA256).Hash -ne $parts[0]) {
       throw 'SHA256 verification failed'
   }
   ```

   Chỉ tiếp tục nếu kiểm tra thành công. Sau khi giải nén, đối chiếu commit,
   tên và SHA-256 của wheel trong `BUILD.json` (nếu có) với lượt chạy đã chọn.
   Wheel từ build CI chưa gắn tag có thể mang phiên bản `0.0.0`; không dùng số
   phiên bản này thay cho commit để xác định nguồn gốc.
3. Các artifact cũ không có `SHA256SUMS`/`BUILD.json` chỉ cho phép đối chiếu
   nguồn bằng lượt chạy và commit trên GitHub; không thể xác minh checksum
   phát hành của chúng bằng quy trình trên. Không tự tạo checksum rồi coi đó là
   checksum do nhà phát hành cung cấp. Nếu cần bằng chứng checksum, chọn bản
   có manifest hoặc chờ bản build mới. Không ghi đè kho PDF/Markdown cũ khi
   kiểm tra.
4. Giữ nguyên tất cả tệp đã giải nén cùng nhau và thử chuyển một PDF đại diện
   (có chữ, bảng, hình/chú thích) vào kho thử riêng. So sánh Markdown, JSON và
   các cảnh báo với PDF gốc trước khi đổi môi trường đang dùng. CI trên runner
   Windows/macOS không thay thế kiểm chứng trực tiếp trên Windows 10 hay Mac M1.

## macOS

- Cài [Homebrew](https://brew.sh) nếu chưa có. Trong bản clone của KenShinNguyen/opendataloader-pdf, mở thư mục gốc, chạy **Setup-Mac.command** một lần. Lệnh cài Python 3.12, Tk, JDK 21 và Maven qua Homebrew. Bản clone biên dịch khi mã nguồn thay đổi. **Update.command** chỉ cập nhật bản clone đang ở main bằng fast-forward.
- Hoặc đăng nhập GitHub, tải và kiểm tra **macos-books** theo hướng dẫn trên, rồi mở archive **MacBooks-<commit>.tar.gz** (bản cũ: **MacBooks.tar.gz**) bằng Finder. Giữ nguyên thư mục MacBooks. Bản này mang theo gói đã biên dịch. Chạy **Setup-Mac.command** để cài môi trường, không cần Maven. Chỉ mở tệp từ nguồn bạn tin cậy.
- Chép sách vào **~/KINDLE/PDF** rồi nhấp đúp **Convert-Books.command**, **Text.command** hoặc **Full.command**. Kết quả trong **~/KINDLE/MARKDOWN**. Để chọn kho khác, dùng `ODL_BOOK_ROOT="$HOME/Documents/Sách" ./Convert-Books.command` trong Terminal.
- **Books.command** mở cửa sổ chọn hoặc kéo thả sách, cài thêm tkinterdnd2 ở lần đầu. Tệp được sao chép vào PDF, bỏ qua tên trùng. Nút chuyển đổi xử lý toàn bộ thư mục. Chờ mỗi lượt kết thúc trước khi chạy lượt khác. OCR tùy chọn qua `brew install tesseract tesseract-lang`. Kiểm tra `tesseract --list-langs` để tìm vie và eng.

## Bản dịch và báo cáo trên cả hai hệ điều hành

Giữ bản Markdown chính để tra cứu mốc trang. **TOC.md** liên kết đến các bản trong **chapters/** (với sách tên TOC, mục lục dùng Contents.md). Chương được suy ra từ tiêu đề, có thể chỉ có một phần nếu không nhận diện được cấu trúc. Bản chia chương bổ sung định nghĩa chú thích tìm thấy trong sách, nối câu có khả năng tiếp diễn qua trang và nối từ ngắt bằng dấu gạch khi từ liền cũng xuất hiện trong phần đó. Kiểm tra lại trước khi dịch.

Mở **quality-report.html** để xem cảnh báo theo trang và dòng. **check-negation** báo thiếu từ phủ định, **check-passage** báo chuỗi ít nhất sáu từ chưa đối chiếu được. Số trong ngoặc được xem như số âm nên có thể báo nhầm số chú thích. Thứ tự số trong bảng được so với thứ tự đọc của PDFium. Đây là dấu hiệu cần kiểm tra thủ công. **LOGS/duplicates.json** ghi các PDF trùng nội dung đã xử lý thành công trong lượt chạy, vẫn giữ từng bản. Thời gian còn lại ước tính theo số sách đã xử lý.

## Windows

1. Cài [Python 3.12 x64](https://www.python.org/downloads/windows/) và [Java 21 x64](https://adoptium.net/temurin/releases/). Chọn thêm Python và Java vào PATH. Công cụ cần Python 3.10+ và Java 11+.
2. Tải **windows-books** từ đúng lượt chạy và kiểm tra nguồn theo hướng dẫn trên. Giải nén archive đã kiểm chứng (hoặc toàn bộ ZIP nếu là bản cũ) vào thư mục riêng, ví dụ **D:\OneDrive\KINDLE**. Giữ các tệp chương trình và tệp .whl cùng nhau.
3. Tạo thư mục **PDF** cạnh tệp .bat và chép sách vào đó. Có thể chia thành thư mục con. Nhấp đúp **Convert-Books.bat**. Lần đầu cần Internet để cài PDFium và Pillow. Thư viện được lưu trong %LOCALAPPDATA%\OpenDataLoaderBooks. Công cụ dùng bản OpenDataLoader đóng gói cùng chương trình.
4. Mở **MARKDOWN** để lấy kết quả. Xem **LOGS\failed-pages.json** để biết các trang cần đối chiếu. Tệp gốc được giữ nguyên. Đóng chương trình trước khi chạy chế độ khác.

| Tệp chạy | Kết quả cho mỗi sách |
| --- | --- |
| Text.bat | Markdown để dịch và báo cáo. Không tạo ảnh. Bảng dùng cú pháp Markdown. |
| Convert-Books.bat | SMART mặc định. Giữ bảng HTML có ô gộp và ảnh được tham chiếu trong media. Các ảnh giống hệt dùng chung một tệp, giữ nguyên mọi vị trí tham chiếu; không tự bỏ ảnh nhỏ. |
| Full.bat | Giữ toàn bộ ảnh do trình trích xuất tạo, bảng HTML, structure.json và ảnh đối chiếu cho trang có cảnh báo công thức hoặc thứ tự bảng. |

Ví dụ với **PDF\Thuế\Tài chính.pdf**, mở **MARKDOWN\Thuế\Tài chính\Tài chính.md**. Sao chép cả thư mục sách để giữ các liên kết ảnh. Để xem số trang gốc, tìm dấu `<!-- PDF page 3 -->` trong mã Markdown. Dùng trình đọc hỗ trợ HTML để xem bảng phức tạp.

## OCR tùy chọn trên CPU

Cài [Tesseract 5 cho Windows](https://tesseract-ocr.github.io/tessdoc/Installation.html) nếu có sách scan. Thêm dữ liệu tiếng Việt **vie** và tiếng Anh **eng** khi cài. Kiểm tra bằng `tesseract --list-langs`. Chương trình dò PATH và thư mục Tesseract-OCR trong Program Files hoặc LocalAppData. Mặc định dùng những ngôn ngữ có sẵn trong cặp vie và eng. Máy chỉ có eng sẽ không đọc tốt dấu tiếng Việt.

Có thể chạy từ PowerShell trong thư mục chương trình để chỉ định kho sách, bắt buộc cả hai ngôn ngữ khi OCR hoặc tắt OCR.

```powershell
.\Convert-Books.bat --root "D:\OneDrive\KINDLE" --ocr vie+eng
.\Text.bat --root "D:\OneDrive\KINDLE" --ocr off
.\Full.bat --root "D:\OneDrive\KINDLE" --force
```

OCR cả trang chỉ chạy với trang nghi scan hoặc văn bản thiếu, ít khớp hay lỗi ký tự. Nếu thiếu bộ ngôn ngữ đã yêu cầu, trang cần OCR được đánh dấu **ocr-unavailable**. Sau khi cài ngôn ngữ, chạy lại. Không cần Docling, PyTorch, GPU hay dịch vụ AI. Sách được xử lý tại máy. Thư mục OneDrive vẫn đồng bộ theo thiết lập của Windows.

Với các trang còn lại, chế độ SMART và FULL đọc chữ nằm trong từng ảnh (bài tập, biểu mẫu, sơ đồ, bảng chụp) và chép vào khối trích dẫn ngay dưới ảnh, sau dấu `<!-- OCR image -->`. Ảnh gốc luôn được giữ. Dòng có độ tin cậy thấp, ảnh lặp từ ba lần, ảnh rất nhỏ, ảnh trong bảng và chữ đã có trong trang được bỏ qua. Trang được gắn **verify-ocr**, trường **ocr_images** ghi số ảnh đã đọc. Chữ trang trí, ô đánh dấu và bảng nhiều cột trong ảnh có thể bị đọc sai thứ tự: đối chiếu với ảnh trước khi dịch. Dùng `--ocr off` để tắt.

## Đọc báo cáo và tiếp tục

- Công cụ luôn dùng bộ xử lý đi kèm. Biến **OPENDATALOADER_PDF_NATIVE** chỉ có tác dụng khi máy không có Java, vì tệp chạy cài riêng có thể cũ hơn công cụ. Khi một sách bị lỗi, thông báo của bộ xử lý được ghi vào **LOGS\conversion.log** và **LOGS\failed-pages.json**.
- Mỗi sách có **quality-report.json**. Trạng thái **review** yêu cầu đọc lại cảnh báo. **ok** chỉ có nghĩa là các phép kiểm tra không phát hiện lỗi. **document_checks** ghi các vấn đề về tiêu đề, ghi chú và ký tự theo dòng Markdown.
- **pages** ghi loại trang, lượt trích xuất đã dùng, số từ, phần từ khớp với PDFium, các số có thể bị thiếu và cảnh báo. Trường **printed_page** ghi số trang in suy đoán từ dãy số lặp theo quy luật ở đầu hoặc cuối trang. Bộ kiểm tra bỏ qua số này khi đối chiếu, vẫn kiểm tra các số trong nội dung. Nếu đầu trang bị lược bỏ chứa một dòng DOI riêng biệt, công cụ chép mã còn thiếu vào cuối trang Markdown và ghi vào **recovered_dois**. Phép đếm từ bỏ qua thứ tự. Khác biệt do đầu trang, chân trang hay cách ngắt từ có thể gây cảnh báo. Trình xử lý dùng cấu trúc được gắn thẻ nếu có, tự nhận diện tiêu đề và chú thích theo khả năng của OpenDataLoader, mặc định bỏ đầu và chân trang được nhận diện.
- Trang có vấn đề về chữ hoặc số được thử lại bằng bố cục khác. Chỉ thay khi điểm đối chiếu tốt hơn mà không phát hiện mất thêm số, hình, bảng hay tiêu đề. Với FULL, **structure.json** lưu lần đầu. Nếu trang có **pass** bằng **retry**, xem thêm **retry\structure.json**. OCR bổ sung nằm trong Markdown.
- Kiểm tra số âm, tiền tệ, thứ tự cột, chú thích và công thức trên PDF gốc. Tesseract có thể đọc sai, đặc biệt với nhiều cột. Phiên bản nhẹ không tự chuyển công thức ảnh sang LaTeX. Ảnh tham chiếu FULL giúp kiểm tra trực quan.
- Lần chạy tiếp theo chỉ bỏ qua sách đã xuất còn nguyên khi PDF, chế độ, ngôn ngữ OCR, mã các bước xử lý, bộ chuyển đổi thực tế (JAR hoặc chương trình native), phiên bản thư viện và dữ liệu OCR vẫn như cũ. Nếu không nhận diện được phiên bản, công cụ không bỏ qua sách hoặc dùng lại checkpoint chưa rõ nguồn. Giữ **LOGS\.resume** khi bị ngắt để dùng lại lượt trích xuất hoàn chỉnh và từng trang OCR đã lưu. Nếu bị ngắt ngay trong lượt Java, lượt đó sẽ chạy lại. Dùng **--force** để làm lại.
- Khi thay kết quả, thư mục cũ được lưu trong **LOGS\backups**. Nếu có bản dịch đã sửa, hãy giữ thêm bản sao riêng. Kiểm tra dung lượng trước khi chạy nhiều sách. Các báo cáo, ảnh và bản sao có thể chứa thông tin riêng tư.
- **LOGS\conversion.log** ghi các lượt chạy. **LOGS\failed-pages.json** liệt kê cảnh báo trang và lỗi cả sách của lượt gần nhất. Sách khóa mật khẩu hoặc bị hỏng sẽ được ghi lỗi và chương trình tiếp tục với sách kế tiếp.

## Chạy từ mã nguồn

Để nhấp đúp trực tiếp trong bản clone cần thêm Maven và JDK. Với môi trường Python đã cài bản SDK của repo, cài `python -m pip install -r scripts/books/requirements.txt` rồi chạy `python scripts/books/convert_books.py --root "D:\OneDrive\KINDLE"`. Bộ kiểm thử dùng `python -m unittest discover -s scripts/books/tests -v`.

## Đối chiếu trước khi dịch

- Xem **quality-report.html** và cột **issues** trong **quality-report.json**. **word_overlap** so sánh số lần xuất hiện của từ, không đo độ chính xác dịch thuật. **check-phrases** cho biết có dòng từ bốn từ trở lên bị mất hoặc thay đổi thứ tự trong bản trích xuất. Xem tối đa năm ví dụ trong **broken_lines**. **check-layout** cảnh báo các chữ rời xếp dọc. Cột đôi, chú thích lề và thứ tự nội bộ của PDF đều có thể gây cảnh báo. Với trang scan, **verify-ocr** vẫn cần kiểm tra ảnh gốc.
- **repairs** ghi các sửa đổi tự động. Công cụ chỉ nối chữ cái đầu khi tìm được từ liền còn thiếu trong PDF. Một số danh sách bị nhận nhầm thành bảng được ghép lại theo các dòng gốc. Bảng có đường kẻ đều có thể được phục hồi từ tọa độ ô. Chế độ FULL lưu ảnh trang để đối chiếu các sửa đổi và cảnh báo bố cục. Các bảng phức tạp và hình minh họa vẫn cần xem lại.
- Đầu trang lặp có số trang tăng đều và thông báo bản quyền giống nhau ở cuối nhiều trang được tách khỏi phép so sánh. **notice_page** trỏ đến bản thông báo trong Markdown. Khi nhãn Chapter hoặc Chương ở đầu trang xuất hiện liên tiếp theo số thứ tự, bản chia chương lấy cả phần dẫn trước tiêu đề của trang mở chương.

### Bố cục và ngữ cảnh trong phiên bản 4

Công cụ dùng lớp chữ và tọa độ PDFium, không yêu cầu mô hình AI mới. Trường `repairs` ghi các thay đổi theo trang.

- `insets` và `columns` sắp lại trang mẫu chồng lấn và mục lục đánh số theo thứ tự lớp chữ khi nội dung khớp.
- `sentence`, `caption`, `continuation` và `word-boundary` dùng văn bản nguồn để kiểm tra vị trí nối câu, dòng và từ. `check-sentence` báo khi cả hai cụm ba từ vẫn có mặt nhưng đoạn nối giữa chúng đã thay đổi. Xem ví dụ trong `sentence_gaps`.
- `mind-map` dùng đường nối và các ô hình bầu dục để tạo danh sách lồng nhau. `paired-columns`, `branches` và `equation` dựng bảng cho một số dạng cột, sơ đồ và công thức có dấu cộng và dấu bằng. Hình dạng khác hoặc sơ đồ chỉ có ảnh vẫn cần xem PDF.
- `quoted-boxes` ghi phần chữ trong khung có nền màu nhạt (ví dụ, đoạn trích) thành khối trích dẫn `>`. Chỉ áp dụng khi chữ trong khung khớp trọn các đoạn Markdown; khung chứa ảnh, bảng hoặc tiêu đề được giữ nguyên. Dòng chấm để viết tiếp trong khung cũng thuộc khối trích dẫn.
- `clipped_margin` giữ phần chữ nghi bị lặp ở mép trên của hình trải qua hai trang. Kiểm tra ảnh gốc trước khi dịch chú thích. FULL giữ ảnh đối chiếu cho các sửa đổi bố cục và cảnh báo liên quan. Trang chỉ nối dòng thông thường không tạo thêm ảnh.

Chạy lại từ PDF để nhận bản mới. Số phiên bản trong báo cáo giúp tránh dùng lại kết quả cũ. Đọc cảnh báo cùng ảnh gốc vì lớp chữ PDF cũng có thể sai thứ tự.

### Đối chiếu sách có chú giải trong phiên bản 5

- `paragraph-labels` đặt số đoạn in ở lề phải trước đoạn tương ứng khi dãy số liên tục và xác định được vị trí trong văn bản. `check-paragraph-labels` báo dãy số còn đứng riêng.
- `spacing` đối chiếu cách viết trong lớp chữ để sửa một số từ bị tách và từ ghép mất gạch nối. `examples` ghép ví dụ có lời sửa với danh sách theo thứ tự xuất hiện.
- `parallel-table` và `comparison-grid` dựng lại một số bảng không viền. `side-by-side` tách các hình đặt cạnh nhau. `check-figures` báo chú thích hình dính nhau.
- `proof-marks` giữ dòng gốc và trình bày riêng phần gạch bỏ, chữ chèn màu đỏ. Xem ảnh trang khi có `verify-proof-marks` trước khi chấp nhận cách sửa.
- `radial` và `flowchart` dùng các đường vẽ trong PDF để nhận diện nhánh. Đối chiếu chiều mũi tên khi có `verify-arrows`. Hình dạng khác và trang scan có thể không có dữ liệu hình học cần thiết.

Chạy lại ở chế độ FULL để có ảnh đối chiếu tại các trang sửa bố cục. Các cảnh báo trong báo cáo là gợi ý rà soát. Đủ chữ và số vẫn có thể sai quan hệ giữa các ô hoặc sai vị trí chú thích.

### Liên kết, biểu mẫu và ghi chú trong phiên bản 6

- Địa chỉ liên kết, giá trị ô biểu mẫu, ghi chú và đoạn tô sáng trong PDF được liệt kê ở cuối trang tương ứng, sau dòng `<!-- PDF annotations: page N -->`. Trong thư mục `chapters`, các danh sách này nằm ở cuối chương để không cắt đôi câu nối qua trang.
- Ghi chú ẩn bị bỏ qua. Ô mật khẩu chỉ ghi `(password)`. Liên kết nội bộ giữa các trang không được liệt kê.
- Chữ số, dấu trừ và ký hiệu toán thiếu mã Unicode được đọc lại từ tên ký tự trong phông nhúng, thay vì thành dấu `?`.

### Thứ tự đọc và số trong phiên bản 7

- `wrapped-table` trả phần chữ chạy cạnh hình về đúng đoạn văn khi nó bị gộp vào cột đầu của bảng. `list-order` đặt lại đoạn văn nằm giữa hai mục danh sách theo vị trí in.
- `paragraph-labels` phục hồi cả số đoạn đã bị bỏ, kể cả khi trang chỉ có một số. Số in cạnh giữa câu được chèn trong câu, không ngắt đoạn.
- `split-words` nối từ bị tách ở chỗ đổi phông, ví dụ một chữ cái in đậm. `exponents` ghi số mũ bằng `<sup>`, ví dụ `10,000<sup>4</sup>`.
- Chữ bị khung cắt che, ví dụ nhãn của các biểu đồ khác nằm chung một tờ hình, không còn lọt vào nội dung và không bị tính là thiếu.
- `merged-cells` tách ô gộp thành từng hàng khi mỗi đoạn trong ô nằm ngang với nhãn hàng của nó. `list-continuation` nối mục danh sách bị cắt ở cuối cột với phần còn lại. `caption-order` đặt chú thích hình về đúng hình.
- `bullet-heading` giữ mục danh sách mở đầu bằng chữ đậm là mục danh sách, không thành tiêu đề.
- Trang được trích xuất lại không còn mang tiêu đề đầu trang và thông báo bản quyền lặp vào nội dung.

### Cột, bảng và khoảng trắng trong phiên bản 8

- Trang và mục lục nhiều cột được đọc hết từng cột, kể cả khi giữa các mục có khoảng trống lớn.
- Bảng không có đường kẻ, hoặc chỉ có đường ngang giữa các hàng, được nhận khi các ô thẳng cột. Hàng có ô trống và ô nhiều dòng vẫn nằm trong bảng.
- `check-bullets` báo trang có dấu đầu dòng được vẽ bằng hình (không phải ký tự) nhưng Markdown thiếu mục danh sách tương ứng. Trường `drawn_bullets` ghi số dấu tìm thấy.
- `check-table-rows` báo trang có các ô thẳng hàng trong PDF nhưng Markdown không còn giữ chúng cùng hàng. Trang đó được kèm ảnh để đối chiếu, các hàng bị mất được ghi trong báo cáo.
- Không thêm khoảng trắng ở chỗ PDF in liền, ví dụ chỉ số dưới (`r1`), dấu ngoặc kép và số thập phân bị đổi phông.
- Ghi chú cuối trang, dòng nguồn, nhãn hình và chân trang in nhỏ không còn thành tiêu đề.

### Kiểu chữ, sơ đồ và mục lục trong phiên bản 9

- Chữ đậm, chữ nghiêng và chỉ số dưới được giữ bằng `**…**`, `*…*` và `<sub>…</sub>`, ví dụ thuật ngữ được định nghĩa hoặc `H<sub>2</sub>O`. Số trang và số bài tập in đậm không được đánh dấu. Bảng HTML giữ chữ đậm, nghiêng và chỉ số dưới khi nội dung và cấu trúc bảng không bị sửa đổi; nếu không thể xác định đúng vị trí, báo `check-table-emphasis` để đối chiếu PDF thay vì đoán.
- Sơ đồ vẽ bằng hộp, mũi tên và nhãn ngắn trên nền màu được cắt thành một ảnh. Các nhãn nằm trong phần mô tả ảnh. Chế độ TEXT vẫn ghi nhãn thành chữ.
- Mục lục đánh số được lồng theo số chương và số mục. Các từ xếp thành cột ngắn dưới câu dẫn trở thành danh sách.
- Dải màu tràn mép lặp từ ba ảnh trong sách bị bỏ. Số trang La Mã cạnh tên phần, ví dụ `Preface xv`, không còn lọt vào nội dung.
- Bảng có đường ngang giữa các hàng được nhận cả khi mỗi ô chứa danh sách riêng dài ngắn khác nhau. Mỗi tham chiếu như `Chapter 3` đứng trên một dòng của ô.
- Đoạn văn bị ngắt giữa trang được nối lại. Gạch nối chỉ dùng để xuống dòng được bỏ khi nối, ví dụ `experi-` và `ence`.

### Tham chiếu ngắt dòng trong phiên bản 10

- Số của tham chiếu bị ngắt xuống dòng ở lại trong câu, ví dụ `Section` / `2 reviews…`, `Fig.` / `3, the characters` hoặc `Chương` / `4`. Trước đây dòng sau có thể thành mục danh sách `2. reviews…`. Công thức ngắt sau dấu `=` cũng được giữ liền.
- Số bài tập đứng riêng một dòng ghi `9.`, không còn thành `9. .`.

### Bảo toàn định dạng và khả năng tái sử dụng trong phiên bản 11

- SMART mặc định giữ mọi vị trí hình xuất hiện, kể cả ký hiệu nhỏ. Chỉ khi thêm `--drop-small-icons` vào lệnh SMART, công cụ mới bỏ ảnh không có mô tả, tối đa 64 × 64 pixel, lặp từ ba tệp giống nhau. Đây không phải nhận dạng ký hiệu: có thể bỏ công thức hoặc ô đánh dấu. Báo cáo trang ghi `icons-removed`, số lượng và tên/mã băm các ảnh bị bỏ; chạy lại không có cờ để khôi phục.
- Cùng PDF nhưng khác phiên bản bộ chuyển đổi, mã hậu xử lý hoặc Tesseract/dữ liệu OCR sẽ không dùng kết quả hay checkpoint cũ. Chưa xác định được phiên bản thì không tự bỏ qua sách.
- Kiểu chữ trong bảng HTML chỉ được khôi phục khi xác định đúng bảng không đổi nội dung/cấu trúc; bảng sửa đổi hoặc trùng nhau nhưng khác kiểu chữ được gắn cảnh báo để kiểm tra nguồn.

### Công thức in bằng ảnh trong phiên bản 15

- Nhiều sách in công thức và ký hiệu bằng ảnh nhỏ nằm giữa dòng chữ. SMART và FULL đặt các ảnh này về đúng chỗ trong câu, ví dụ `the sub-statements ![](…) and ![](…).`, thay vì để thành khối riêng dưới đoạn văn. Câu bị ngắt ở chỗ có ảnh được nối lại.
- Ảnh chỉ được chuyển khi chữ in hai bên (hoặc ở cạnh sát ảnh, nếu ảnh mở đầu hay kết thúc đoạn) khớp đúng một chỗ trên trang. Công thức đứng riêng dòng, hình lớn, đường kẻ, ảnh trong bảng và chỗ chưa chắc chắn giữ nguyên vị trí cũ. Trường `inline_images` của từng trang ghi số ảnh đã đặt vào câu.
- OCR không chép chữ của các ảnh đã nằm trong câu. Ảnh không được đổi thành chữ hay LaTeX.
