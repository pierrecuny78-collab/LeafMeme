package com.leafvibe.leafmeme
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
private val Green=Color(0xFF28734A); private val Brown=Color(0xFF9A704B)
private data class Meme(val topic:String,val top:String,val bottom:String)
class MainActivity:ComponentActivity(){override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);setContent{MemeScreen()}}}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun MemeScreen(){
 val ctx=LocalContext.current; val prefs=remember{ctx.getSharedPreferences("leafmeme",0)}
 fun load():List<Meme> = try { val a=JSONArray(prefs.getString("memes","[]"));(0 until a.length()).map{val o=a.getJSONObject(it);Meme(o.optString("topic"),o.optString("top"),o.optString("bottom"))} }catch(_:Exception){emptyList()}
 var memes by remember{mutableStateOf(load())}; var topic by remember{mutableStateOf("")};var top by remember{mutableStateOf("")};var bottom by remember{mutableStateOf("")};var cat by remember{mutableStateOf("Humour")};var expanded by remember{mutableStateOf(false)}
 fun save(list:List<Meme>){memes=list;val a=JSONArray();list.forEach{a.put(JSONObject().put("topic",it.topic).put("top",it.top).put("bottom",it.bottom))};prefs.edit().putString("memes",a.toString()).apply()}
 MaterialTheme(colorScheme=lightColorScheme(primary=Green,secondary=Brown)){Scaffold(topBar={CenterAlignedTopAppBar(title={Text("LeafMeme")})}){pad->
 Column(Modifier.fillMaxSize().padding(pad).padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
 Text("Atelier à memes",style=MaterialTheme.typography.headlineSmall)
 Text("Prépare tes légendes, classe tes idées et partage-les. Les flux de tendances en ligne viendront dans une prochaine version.")
 ExposedDropdownMenuBox(expanded=expanded,onExpandedChange={expanded=it}){OutlinedTextField(value=cat,onValueChange={},readOnly=true,label={Text("Catégorie")},modifier=Modifier.menuAnchor().fillMaxWidth());ExposedDropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){listOf("Humour","Animaux","Jeux vidéo","Actualité","Réaction").forEach{DropdownMenuItem(text={Text(it)},onClick={cat=it;expanded=false})}}}
 OutlinedTextField(value=topic,onValueChange={topic=it},label={Text("Sujet du meme")},modifier=Modifier.fillMaxWidth(),singleLine=true)
 OutlinedTextField(value=top,onValueChange={top=it},label={Text("Texte du haut")},modifier=Modifier.fillMaxWidth())
 OutlinedTextField(value=bottom,onValueChange={bottom=it},label={Text("Texte du bas")},modifier=Modifier.fillMaxWidth())
 Button(onClick={if(topic.isNotBlank()){save(listOf(Meme("$cat • $topic",top,bottom))+memes);topic="";top="";bottom=""}},modifier=Modifier.fillMaxWidth()){Text("Enregistrer mon meme")}
 Text("Mes idées • ${memes.size}",style=MaterialTheme.typography.titleMedium)
 LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){itemsIndexed(memes){i,m->
 ElevatedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
 Text(m.topic,color=Green,style=MaterialTheme.typography.labelMedium);Text(m.top,style=MaterialTheme.typography.titleMedium);Text(m.bottom)
 Row{TextButton(onClick={val t=listOf(m.top,m.bottom).filter{it.isNotBlank()}.joinToString("\n");ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,t),"Partager le meme"))}){Text("Partager")};TextButton(onClick={save(memes.filterIndexed{idx,_->idx!=i})}){Text("Supprimer")}}
 }}
 }}
 }
}}}
