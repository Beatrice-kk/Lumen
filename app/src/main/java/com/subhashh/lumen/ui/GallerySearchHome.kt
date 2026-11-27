package com.subhashh.lumen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.subhashh.lumen.R
import com.subhashh.lumen.ai.Person
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.people.FaceAvatar
import com.subhashh.lumen.ui.theme.Lumen

@Composable
internal fun GallerySearchHome(
    dates: List<Pair<GalleryDateRange, MediaItem>>?,
    people: List<Pair<Person, MediaItem>>,
    places: List<GalleryPlace>,
    things: Map<String, List<MediaItem>>,
    recent: List<String>,
    contentPadding: PaddingValues,
    onDate: (GalleryDateRange) -> Unit,
    onPerson: (Person) -> Unit,
    onPlace: (GalleryPlace) -> Unit,
    onThing: (String) -> Unit,
    onTerm: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val inset = PaddingValues(horizontal = 16.dp)
    val spacing = Arrangement.spacedBy(9.dp)
    LazyColumn(modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(13.dp)) {
        if (dates == null || dates.isNotEmpty()) item("date-shortcuts") {
            if (dates == null) {
                Spacer(Modifier.height(83.dp))
            } else LazyRow(contentPadding = inset, horizontalArrangement = spacing) {
                items(dates, key = { it.first.title }) { (date, cover) ->
                    Column(
                        Modifier.width(74.dp).clip(Lumen.shapes.cover).clickable { onDate(date) },
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        GalleryCover(cover, Modifier.size(width = 74.dp, height = 59.dp).clip(Lumen.shapes.cover))
                        Text(stringResource(date.title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (people.isNotEmpty() || places.isNotEmpty() || things.isNotEmpty()) {
            item("smart-heading") { GallerySectionHeading(R.string.phase4_classes, Modifier.padding(horizontal = 16.dp)) }
        }
        if (people.isNotEmpty()) item("person-shortcuts") {
            LazyRow(contentPadding = inset, horizontalArrangement = spacing) {
                items(people.take(16), key = { it.first.id }) { (person, cover) ->
                    val label = person.name ?: stringResource(R.string.search_person_unnamed)
                    FaceAvatar(person, cover, Modifier.size(58.dp).clip(CircleShape)
                        .clickable { onPerson(person) }.semantics { contentDescription = label })
                }
            }
        }
        if (places.isNotEmpty()) item("place-shortcuts") {
            LazyRow(contentPadding = inset, horizontalArrangement = spacing) {
                items(places.take(24), key = { it.title }) { place ->
                    Row(
                        Modifier.clip(Lumen.shapes.field).background(Lumen.colors.card)
                            .clickable { onPlace(place) }.padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(LumenIcons.Location, null, tint = Lumen.colors.accent, modifier = Modifier.size(18.dp))
                        Text(place.title)
                    }
                }
            }
        }
        val kinds = galleryKinds.distinctBy { it.second }.filter { it.second in things }
        if (kinds.isNotEmpty()) item("thing-shortcuts") {
            LazyRow(contentPadding = inset, horizontalArrangement = spacing) {
                items(kinds, key = { it.second }) { (label, query) ->
                    Text(stringResource(label), modifier = Modifier.clip(Lumen.shapes.field).background(Lumen.colors.card)
                        .clickable { onThing(query) }.padding(horizontal = 12.dp, vertical = 11.dp))
                }
            }
        }
        if (recent.isNotEmpty()) item("history") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    GallerySectionHeading(R.string.phase4_history, Modifier.weight(1f))
                    TextButton(onClick = onClear) { Text(stringResource(R.string.main_search_clear)) }
                }
                Column(Modifier.clip(Lumen.shapes.card).background(Lumen.colors.card)) {
                    recent.forEach { term ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onTerm(term) }.padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(LumenIcons.History, null, tint = Lumen.colors.secondary, modifier = Modifier.size(17.dp))
                            Text(term, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
