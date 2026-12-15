class PatchSignals { companion object { fun remove(vararg s: String) = s } }
fun f(x: com.example.Store) {
  PatchSignals.remove("first-name")
  x.removeSignals("first-name")
}
