extension Array {
    /// In Teile zu höchstens [size] Einträgen (wie chunked in Kotlin); leer = kein Teil.
    func chunks(of size: Int) -> [[Element]] {
        stride(from: 0, to: count, by: size).map { Array(self[$0..<Swift.min($0 + size, count)]) }
    }
}
