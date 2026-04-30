/**
 * Make sure a path is usable as a `<Image source={{ uri }} />` URI. On
 * Android the native module returns absolute paths like
 * `/data/data/<pkg>/cache/markers/foo.png`. RN Image accepts either
 * `file://` URIs or a plain absolute path.
 */
export function pathToUri(path: string): string {
  if (
    path.startsWith('file://') ||
    path.startsWith('content://') ||
    path.startsWith('data:')
  ) {
    return path;
  }
  return 'file://' + path;
}

/**
 * Inline 1x1 white PNG. Used by the Dev-Mode skip button so we can populate
 * the gallery with 20 placeholder images without doing any disk I/O.
 */
export const DUMMY_WHITE_PNG_URI =
  'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkAAIAAAoAAv/lxKUAAAAASUVORK5CYII=';
