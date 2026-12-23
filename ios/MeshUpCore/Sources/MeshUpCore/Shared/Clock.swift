import Foundation

/// Uhrzeit und Datum, überall gleich geschrieben: „09:49“ wie in der App. `.shortened` ließe im Deutschen die führende Null weg
/// („9:49“) – neben den Zeiten im Chat sähe das uneinheitlich aus.
public extension Date {
    /// „09:49“ bzw. „9:49 AM“.
    var clock: String { formatted(.dateTime.hour().minute()) }

    /// „23. Dez. 2026, 09:49“; [wide] schreibt den Monat aus.
    func dayAndClock(wide: Bool = false) -> String {
        formatted(.dateTime.day().month(wide ? .wide : .abbreviated).year().hour().minute())
    }
}
