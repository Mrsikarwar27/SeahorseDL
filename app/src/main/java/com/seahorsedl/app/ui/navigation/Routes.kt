package com.seahorsedl.app.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute

@Serializable
data object TasksRoute

@Serializable
data class PlaylistRoute(val url: String)

@Serializable
data object HistoryRoute

@Serializable
data object SettingsRoute
