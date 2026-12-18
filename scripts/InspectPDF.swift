import Foundation
import PDFKit
// An independent reader for the disposable two-page sample export.
guard CommandLine.arguments.count == 2,
      let pdf = PDFDocument(url: URL(fileURLWithPath:CommandLine.arguments[1])),
      pdf.pageCount == 2,
      let page = pdf.page(at:1), let text = page.string,
      text.contains("The full watch gives a rate of 1.5 visits per minute.") else { exit(1) }
print("PDFKit verified two pages and the page-two quotation.")
