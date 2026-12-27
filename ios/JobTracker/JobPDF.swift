import UIKit

/// Letter pages laid out like the Android app's PDF, breaking long text between lines.
struct JobPDF {
    private static let page = CGRect(x: 0, y: 0, width: 612, height: 792)
    private static let margin: CGFloat = 48, top: CGFloat = 44, bottom: CGFloat = 724
    private static let width = page.width - margin * 2
    private static let ink = UIColor(red: 32 / 255, green: 43 / 255, blue: 48 / 255, alpha: 1)
    private static let muted = UIColor(red: 91 / 255, green: 105 / 255, blue: 111 / 255, alpha: 1)
    private static let accent = UIColor(red: 39 / 255, green: 102 / 255, blue: 80 / 255, alpha: 1)
    private static let line = UIColor(red: 218 / 255, green: 225 / 255, blue: 224 / 255, alpha: 1)
    private static let fill = UIColor(red: 242 / 255, green: 246 / 255, blue: 244 / 255, alpha: 1)

    private let context: UIGraphicsPDFRendererContext
    private let title: String
    private let company: String
    private var number = 0
    private var y: CGFloat = 0

    static func make(_ job: Job, _ options: PDFOptions, company: String) throws -> URL {
        let title = !job.title.isBlank ? job.title : options.clients ? job.label : "Job summary"
        let images = try options.photos.filter(\.included).map { photo in
            guard let data = try? Data(contentsOf: Store.url(photo.name)), let small = try? Photo.prepare(data, pixels: 1200), let image = UIImage(data: small) else {
                throw APIError("A selected photo is unavailable. Turn it off and try again.")
            }
            return (image, photo.caption.isBlank ? "Reference photo" : photo.caption)
        }
        let safe = title.filter { $0.isLetter || $0.isNumber || " ._-".contains($0) }.trimmingCharacters(in: .whitespaces).prefix(70)
        let folder = URL.temporaryDirectory.appending(path: "exports/\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = folder.appending(path: "\(safe.isEmpty ? "Job" : safe) - Job summary.pdf")
        try UIGraphicsPDFRenderer(bounds: page).writePDF(to: url) { context in
            var pdf = JobPDF(context: context, title: title, company: company.split(whereSeparator: \.isWhitespace).joined(separator: " "))
            pdf.draw(job, options, images)
        }
        return url
    }

    private init(context: UIGraphicsPDFRendererContext, title: String, company: String) {
        (self.context, self.title, self.company) = (context, title, company)
    }

    private mutating func draw(_ job: Job, _ options: PDFOptions, _ images: [(UIImage, String)]) {
        newPage()
        Self.accent.setFill()
        context.fill(CGRect(x: Self.margin, y: y, width: 32, height: 3))
        y += 16
        if !company.isEmpty {
            text(company, 16, bold: true, Self.accent)
            y += 12
        }
        text("JOB SUMMARY", 10, bold: true, Self.accent)
        y += 9
        text(title, 25, bold: true)
        y += 22

        func phone(_ person: Person) -> String { options.phones && !person.phone.isBlank ? "  |  \(Phone.display(person.phone))" : "" }
        if options.clients { section("Prepared for", job.clients.filter { !$0.name.isBlank }.map { $0.name + phone($0) }.joined(separator: "\n")) }
        if options.site { section("Job site", job.address) }
        if options.schedule && !job.startDate.isBlank { section("Schedule", job.scheduleSummary) }
        if options.work { section("Scope of work", job.description) }
        if options.materials { materials(job, prices: options.prices) }
        if options.workers {
            section("External contractors", job.workers.filter { !$0.name.isBlank }.map { $0.name + ($0.work.isBlank ? "" : " - \($0.work)") + phone($0) }.joined(separator: "\n"))
        }
        for (image, caption) in images { photo(image, caption) }
        footer()
    }

    // MARK: Pages

    private mutating func newPage() {
        if number > 0 { footer() }
        context.beginPage()
        number += 1
        y = Self.top
        guard number > 1 else { return }
        let report = string("JOB SUMMARY", 9, bold: true, Self.muted)
        if company.isEmpty { report.draw(at: CGPoint(x: Self.margin, y: y)) } else {
            single(company, 9, bold: true, CGRect(x: Self.margin, y: y, width: Self.width - report.size().width - 24, height: 12))
            report.draw(at: CGPoint(x: Self.page.width - Self.margin - report.size().width, y: y))
        }
        rule(y + 20)
        y += 34
    }

    private func footer() {
        rule(743)
        let count = string("Page \(number)", 9, Self.muted)
        single(title.replacingOccurrences(of: "\n", with: " "), 9, CGRect(x: Self.margin, y: 751, width: Self.width - 90, height: 12))
        count.draw(at: CGPoint(x: Self.page.width - Self.margin - count.size().width, y: 751))
    }

    private mutating func ensure(_ height: CGFloat) { if y + height > Self.bottom { newPage() } }

    // MARK: Pieces

    private func string(_ value: String, _ size: CGFloat, bold: Bool = false, _ color: UIColor = JobPDF.ink) -> NSAttributedString {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = 3
        return NSAttributedString(string: value, attributes: [.font: UIFont.systemFont(ofSize: size, weight: bold ? .bold : .regular), .foregroundColor: color, .paragraphStyle: style])
    }

    private func single(_ value: String, _ size: CGFloat, bold: Bool = false, _ box: CGRect) {
        string(value, size, bold: bold, Self.muted).draw(with: box, options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine], context: nil)
    }

    private func rule(_ y: CGFloat) {
        Self.line.setFill()
        context.fill(CGRect(x: Self.margin, y: y, width: Self.width, height: 1))
    }

    private func box(_ height: CGFloat) {
        Self.fill.setFill()
        UIBezierPath(roundedRect: CGRect(x: Self.margin, y: y, width: Self.width, height: height), cornerRadius: 5).fill()
    }

    /// Draws text one line at a time, starting a new page whenever a line doesn't fit.
    private mutating func text(_ value: String, _ size: CGFloat = 11, bold: Bool = false, _ color: UIColor = JobPDF.ink, width: CGFloat = width) {
        let value = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return }
        let storage = NSTextStorage(attributedString: string(value, size, bold: bold, color))
        let layout = NSLayoutManager()
        let container = NSTextContainer(size: CGSize(width: width, height: .greatestFiniteMagnitude))
        container.lineFragmentPadding = 0
        layout.addTextContainer(container)
        storage.addLayoutManager(layout)
        var glyph = 0
        while glyph < layout.numberOfGlyphs {
            var range = NSRange()
            let box = layout.lineFragmentRect(forGlyphAt: glyph, effectiveRange: &range)
            ensure(box.height)
            layout.drawGlyphs(forGlyphRange: range, at: CGPoint(x: Self.margin, y: y - box.minY))
            y += box.height
            glyph = NSMaxRange(range)
        }
    }

    private mutating func section(_ name: String, _ value: String) {
        guard !value.isBlank else { return }
        ensure(76)
        y += 10
        rule(y)
        y += 12
        text(name, 12, bold: true, Self.accent)
        y += 8
        text(value)
        y += 12
    }

    private mutating func materials(_ job: Job, prices: Bool) {
        let items = job.inventory.filter { !$0.name.isBlank }
        guard !items.isEmpty else { return }
        func name(_ item: Material) -> String { "\(item.quantity.isBlank ? "1" : item.quantity) x \(item.name)" }
        guard prices else { return section("Materials", items.map { name($0) + ($0.notes.isBlank ? "" : "  |  \($0.notes)") }.joined(separator: "\n")) }
        materialHeader()
        for item in items {
            if y + 89 > Self.bottom {
                newPage()
                materialHeader()
            }
            let amount = string(item.priceText.isBlank ? "Not entered" : Price.display(item.priceText), 11, bold: true)
            let (start, startPage) = (y, number)
            amount.draw(at: CGPoint(x: Self.page.width - Self.margin - amount.size().width, y: y))
            text(name(item), bold: true, width: Self.width - 157)
            if !item.notes.isBlank {
                y += 5
                text(item.notes, 11, Self.muted, width: Self.width - 157)
            }
            if number == startPage { y = max(y, start + amount.size().height) }
            y += 11
            ensure(14)
            rule(y)
            y += 13
        }
        guard job.hasPrices else { return }
        ensure(66)
        y += 12
        box(42)
        let total = string(Price.money(job.total), 14, bold: true, Self.accent)
        string("Entered prices", 14, bold: true, Self.accent).draw(at: CGPoint(x: Self.margin + 12, y: y + 12))
        total.draw(at: CGPoint(x: Self.page.width - Self.margin - 12 - total.size().width, y: y + 12))
        y += 54
    }

    private mutating func materialHeader() {
        ensure(38)
        box(27)
        let price = string("PRICE", 10, bold: true, Self.muted)
        string("MATERIAL / DESCRIPTION", 10, bold: true, Self.muted).draw(at: CGPoint(x: Self.margin + 10, y: y + 7))
        price.draw(at: CGPoint(x: Self.page.width - Self.margin - 10 - price.size().width, y: y + 7))
        y += 38
    }

    private mutating func photo(_ image: UIImage, _ caption: String) {
        let tallest: CGFloat = image.size.height > image.size.width * 1.35 ? 420 : 240
        let scale = min(Self.width / image.size.width, tallest / image.size.height)
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        ensure(size.height + 84)
        image.draw(in: CGRect(x: Self.margin + (Self.width - size.width) / 2, y: y, width: size.width, height: size.height))
        y += size.height + 9
        text(caption, 10, Self.muted)
        y += 21
    }
}
