import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Turns a photo upright, limits its longest side to 1024 pixels and writes a new JPEG. Location and
/// all other metadata stay behind, because only the pixels are copied. Returns nil if the photo cannot
/// be read.
func encodePhotoForUpload(_ photo: Data) -> Data? {
    let options: [CFString: Any] = [
        kCGImageSourceCreateThumbnailFromImageAlways: true,
        kCGImageSourceCreateThumbnailWithTransform: true,
        kCGImageSourceThumbnailMaxPixelSize: 1024,
    ]
    guard let source = CGImageSourceCreateWithData(photo as CFData, nil),
          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    else { return nil }

    let output = NSMutableData()
    guard let destination = CGImageDestinationCreateWithData(output, UTType.jpeg.identifier as CFString, 1, nil)
    else { return nil }
    CGImageDestinationAddImage(
        destination,
        image,
        [kCGImageDestinationLossyCompressionQuality: 0.88] as CFDictionary
    )
    return CGImageDestinationFinalize(destination) ? output as Data : nil
}
