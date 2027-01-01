package pl.unomaps

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** A string array as the app ships it, read from the resource file: these tests run without Android. */
fun strings(folder: String, name: String): List<String> {
    val file = File("src/main/res/$folder/strings.xml")
    val arrays = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string-array")
    val array = (0 until arrays.length).map { arrays.item(it) as Element }.single { it.getAttribute("name") == name }
    val items = array.getElementsByTagName("item")
    return (0 until items.length).map { items.item(it).textContent }
}
