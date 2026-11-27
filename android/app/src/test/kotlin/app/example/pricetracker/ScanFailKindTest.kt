package app.example.pricetracker

import app.example.pricetracker.receipt.FailKind
import app.example.pricetracker.receipt.failKind
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanFailKindTest {
    @Test fun passwordProtectedPdfsAreRecognisedAndDamagedFilesToo() {
        assertEquals(FailKind.PasswordProtected, failKind(SecurityException("password required")))
        assertEquals(FailKind.Damaged, failKind(java.io.IOException("not a PDF")))
        assertEquals(FailKind.Damaged, failKind(IllegalArgumentException("bad image")))
        assertEquals(FailKind.Other, failKind(IllegalStateException("?")))
    }
}
