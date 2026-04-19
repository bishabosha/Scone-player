package metalsmediaplayer

import calico.*
import calico.html.io.{*, given}
import calico.syntax.*
import cats.effect.IO
import cats.syntax.all.*
import fs2.concurrent.SignallingRef
import fs2.dom.HtmlElement
import metalsmediaplayer.shared.*
import org.scalajs.dom

import scala.scalajs.js

private[metalsmediaplayer] object MediaPlayerViews:
  import MediaPlayerDomIds.*
  import MediaPlayerSupport.*

  private def playerTitleBarHealthPills(state: AppState): List[cats.effect.Resource[IO, fs2.dom.Node[IO]]] =
    currentTorrentStatus(state).toList.flatMap { status =>
      List(
        span(
          cls := List("overlay-health-pill", "overlay-health-emphasis", torrentHealthClass(state, status)),
          torrentHealthLabel(state, status)
        ),
        span(
          cls := "overlay-health-pill",
          s"${status.peers} peers"
        ),
        span(
          cls := "overlay-health-pill",
          s"↓ ${formatRate(status.downloadSpeed)}"
        ),
        span(
          cls := "overlay-health-pill",
          s"${formatPercent(torrentAheadProgress(state, status))} ahead"
        ),
        span(
          cls := "overlay-health-pill",
          s"${formatPercent(torrentReadyProgress(status))} ready"
        )
      )
    }

  def titleBar(state: SignallingRef[IO, AppState], controller: MediaPlayerController) =
    div(
      cls <-- state.map(current =>
        List("titlebar", if current.screen == Screen.Home then "visible" else "hidden")
      ),
      div(
        cls := "titlebar-inner",
        div(
          cls := "titlebar-group",
          div(
            cls := "brand",
            strong("Metals Media"),
            span("Queue")
          )
        ),
        div(
          cls := "titlebar-group",
          span(
            cls := "status-pill",
            hidden <-- state.map(current => current.screen == Screen.Home && current.torrentStatuses.isEmpty),
            state.map(current =>
              currentTorrentStatus(current).map(_.phase).getOrElse("Ready")
            )
          )
        )
      )
    )

  def playerTitleBar(state: SignallingRef[IO, AppState], controller: MediaPlayerController) =
    div(
      cls := "player-titlebar",
      div(
        cls := "player-titlebar-group",
        div(
          cls := "player-title-copy",
          div(cls := "player-titlebar-kicker", "Metals Media"),
          div(
            cls := "player-titlebar-name",
            state.map(current => activeItem(current).map(_.name).getOrElse("Now Playing"))
          ),
          div(
            cls := "player-titlebar-meta",
            state.map(playerMetadataText)
          ),
          div(
            cls := "player-titlebar-torrent",
            hidden <-- state.map(current => currentTorrentStatus(current).isEmpty),
            state.map(current =>
              currentTorrentStatus(current).map(_.message).getOrElse("")
            )
          ),
          div(
            cls := "player-titlebar-health-row",
            hidden <-- state.map(current => playerTitleBarHealthPills(current).isEmpty),
            children <-- state.map(playerTitleBarHealthPills)
          )
        )
      ),
      div(
        cls := "player-titlebar-group",
        span(
          cls := "status-pill",
          hidden <-- state.map(current => currentTorrentStatus(current).isEmpty),
          state.map(current =>
            currentTorrentStatus(current).map(_.phase).getOrElse("")
          )
        )
      )
    )

  def homeView(
      state: SignallingRef[IO, AppState],
      playlistState: SignallingRef[IO, Vector[SourceItem]],
      activeIdState: SignallingRef[IO, Option[String]],
      controller: MediaPlayerController
  ) =
    div(
      cls <-- state.map { current =>
        List(
          "main-grid",
          if current.torrentStatuses.nonEmpty then "has-sidebar" else "single-pane",
          if current.dropActive then "dropzone-active" else "",
          if current.screen == Screen.Home then "screen-visible" else "screen-hidden"
        ).filter(_.nonEmpty)
      },
      onDragEnter --> (_.evalMap(_ => controller.setDropActive(true) *> controller.noteInteraction).drain),
      onDragOver --> (_.evalMap(event => event.preventDefault *> controller.setDropActive(true)).drain),
      onDragLeave --> (_.evalMap(_ => controller.setDropActive(false)).drain),
      onDrop --> (_.evalMap { event =>
        val files = event.asInstanceOf[js.Dynamic].dataTransfer.files.asInstanceOf[js.Array[js.Dynamic]].toList
        val paths = files.flatMap(file => file.selectDynamic("path").asInstanceOf[js.UndefOr[String]].toOption)
        event.preventDefault *> controller.setDropActive(false) *> controller.handleDroppedFiles(paths)
      }.drain),
      div(
        cls := "home-columns",
        hidden <-- state.map(_.torrentStatuses.isEmpty),
        torrentPanel(state, controller)
      ),
      playlistPanel(state, playlistState, activeIdState, controller)
    )

  def torrentPanel(state: SignallingRef[IO, AppState], controller: MediaPlayerController) =
    div(
      cls := "torrent-panel",
      hidden <-- state.map(_.torrentStatuses.isEmpty),
      div(cls := "panel-title", "Transfers"),
      div(
        cls := "torrent-list",
        children <-- state.map { current =>
          if current.torrentStatuses.isEmpty then
            List(
              div(
                cls := "torrent-card torrent-empty",
                div(cls := "torrent-name", "No active torrents"),
                div(cls := "torrent-meta", "Open a magnet, .torrent file, or remote .torrent URL when you want streaming acquisition.")
              )
            )
          else
            current.torrentStatuses.values.toList.map { status =>
              val visibleProgress =
                if status.currentFileProgress > 0 then status.currentFileProgress else status.progress
              val header =
                div(
                  cls := "torrent-card-head",
                  div(
                    cls := "torrent-card-copy",
                    div(cls := "torrent-name", status.name.getOrElse(status.sessionId)),
                    div(cls := "torrent-meta", status.currentFileName.orElse(Some(status.message)).getOrElse(status.phase))
                  ),
                  div(cls := "torrent-percent", f"${visibleProgress * 100}%.0f%%")
                )
              val progress =
                div(
                  cls := "torrent-progress-track",
                  div(
                    cls := "torrent-progress-fill",
                    styleAttr := f"width: ${visibleProgress * 100}%.3f%%;"
                  )
                )
              val stats =
                if status.uploadSpeed > 0d then
                  div(
                    cls := "torrent-stats",
                    span(s"${status.peers} peers"),
                    span(s"↑ ${formatRate(status.uploadSpeed)}")
                  )
                else
                  div(
                    cls := "torrent-stats",
                    span(s"${status.peers} peers")
                  )

              if status.phase == "complete" then
                div(
                  cls := "torrent-card",
                  header,
                  progress,
                  stats,
                  div(
                    cls := "torrent-card-actions",
                    button(
                      cls := "torrent-card-action",
                      onClick(controller.stopSeeding(status.sessionId)),
                      "Stop seeding"
                    )
                  )
                )
              else
                div(
                  cls := "torrent-card",
                  header,
                  progress,
                  stats
                )
            }
        }
      )
    )

  def playlistPanel(
      state: SignallingRef[IO, AppState],
      playlistState: SignallingRef[IO, Vector[SourceItem]],
      activeIdState: SignallingRef[IO, Option[String]],
      controller: MediaPlayerController
  ) =
    div(
      cls := "playlist-panel",
      div(
        cls := "panel-header",
        div(
          cls := "panel-header-row",
          div(
            cls := "panel-title-block",
            div(cls := "panel-title", "Queue"),
            div(
              cls := "panel-subtitle",
              state.map(current =>
                if current.playlist.isEmpty then "Open files, paste a URL, or drop media here."
                else s"${current.playlist.size} item${if current.playlist.size == 1 then "" else "s"}"
              )
            )
          ),
          div(
            cls := "panel-actions",
            button(
              cls := "panel-action-button",
              onClick(controller.openMediaFiles),
              span(cls := "panel-action-icon icon-glyph icon-folder"),
              span(cls := "sr-only", "Open Files")
            ),
            button(
              cls := "panel-action-button",
              onClick(controller.openUrlModal),
              span(cls := "panel-action-icon icon-glyph icon-link"),
              span(cls := "sr-only", "Open URL")
            )
          )
        )
      ),
      div(
        cls := "playlist-items",
        children <-- playlistState.map(playlistChildren(activeIdState, controller, _))
      )
    )

  private def playlistChildren(
      activeIdState: SignallingRef[IO, Option[String]],
      controller: MediaPlayerController,
      playlist: Vector[SourceItem]
  ) =
    if playlist.isEmpty then
      List(
        div(
          cls := "playlist-empty",
          div(cls := "playlist-empty-title", "Nothing queued yet"),
          div(cls := "playlist-empty-copy", "Use Files or URL above, or drop media here.")
        )
      )
    else
      playlist.toList.map(item => playlistRow(activeIdState, controller, item))

  private def playlistItemClasses(activeId: Option[String], itemId: String) =
    List("playlist-item", if activeId.contains(itemId) then "active" else "").filter(_.nonEmpty)

  private def playlistRow(activeIdState: SignallingRef[IO, Option[String]], controller: MediaPlayerController, item: SourceItem) =
    button(
      cls <-- activeIdState.map(activeId => playlistItemClasses(activeId, item.id)),
      onClick(controller.handlePlaylistSelection(item.id)),
      span(cls := "playlist-item-title", item.name)
    )

  def playerView(
      state: SignallingRef[IO, AppState],
      menuState: SignallingRef[IO, MenuSnapshot],
      controller: MediaPlayerController
  ) =
    div(
      idAttr := playerShellId,
      cls <-- state.map(current => List("player-shell", if current.screen == Screen.Player then "screen-visible" else "screen-hidden")),
      div(
        cls := "player-surface",
        div(
          idAttr := playerVideoId,
          cls := "player-video",
          onClick(controller.togglePlayPause)
        )
      ),
      div(
        cls <-- state.map { current =>
          List(
            "player-loading",
            if current.screen == Screen.Player && current.activeId.nonEmpty &&
                (!current.playback.loaded || current.playbackProblem.nonEmpty)
            then "visible"
            else "hidden"
          )
        },
        div(
          cls := "player-loading-label",
          children <-- state.map(current => List(span(current.playbackProblem.getOrElse("Loading media..."))))
        )
      ),
      div(
        cls <-- state.map(current => List("player-overlay", if current.chromeVisible then "visible" else "hidden")),
        div(
          cls := "overlay-top",
          playerTitleBar(state, controller)
        ),
        div(
          cls := "overlay-bottom",
          div(
            cls := "player-overlay-panel",
            timelineCard(state, controller),
            audioMenu(state, menuState, controller),
            subtitleMenu(state, menuState, controller)
          )
        )
      )
    )

  def timelineCard(state: SignallingRef[IO, AppState], controller: MediaPlayerController) =
    div(
      cls := "timeline-card",
      div(
        cls := "scrubber-shell",
        div(cls := "scrubber-track scrubber-track-base"),
        div(
          cls := "scrubber-download-layer",
          children <-- state.map { current =>
            timelineDownloadRanges(current).map { range =>
              div(
                cls := "scrubber-track scrubber-track-download",
                styleAttr := f"left: ${range.start * 100}%.3f%%; width: ${(range.end - range.start) * 100}%.3f%%;"
              )
            }
          }
        ),
        div(
          cls := "scrubber-track scrubber-track-played",
          styleAttr <-- state.map(current => f"width: ${timelinePlayedProgress(current) * 100}%.3f%%;")
        ),
      input.withSelf { self =>
          (
            cls := "scrubber scrubber-input",
            tpe := "range",
            minAttr := "0",
            maxAttr := "1000",
            stepAttr := "1",
            value <-- state.map(current =>
              if effectiveDuration(current) <= 0 then "0"
              else math.round(timelinePlayedProgress(current) * 1000d).toString
            ),
            onInput --> (_.evalMap(_ =>
              self.value.get.flatMap(value =>
                controller.seekPercent(value.toDoubleOption.getOrElse(0d) / 1000d)
              )
            ).drain)
          )
        }
      ),
      div(
        cls := "timeline-status",
        span(
          cls := "timeline-times",
          state.map { current =>
            s"${formatTime(displayedCurrentTime(current))} / ${formatTime(effectiveDuration(current))}"
          }
        )
      ),
      div(
        cls := "player-control-strip",
        div(
          cls := "player-cluster player-cluster-main",
          button(
            cls := "icon-button transport-button",
            onClick(controller.seekRelative(-10)),
            span(cls := "icon-glyph icon-rewind"),
            span(cls := "sr-only", "Back 10 seconds")
          ),
          button(
            cls <-- state.map(current =>
              List(
                "icon-button",
                "transport-button",
                "play-toggle-button",
                if current.playback.paused then "is-paused" else "is-playing"
              )
            ),
            onClick(controller.togglePlayPause),
            span(
              cls <-- state.map(current =>
                List("icon-glyph", if current.playback.paused then "icon-play" else "icon-pause")
              )
            ),
            span(
              cls := "sr-only",
              state.map(current => if current.playback.paused then "Play" else "Pause")
            )
          ),
          button(
            cls := "icon-button transport-button",
            onClick(controller.seekRelative(10)),
            span(cls := "icon-glyph icon-forward"),
            span(cls := "sr-only", "Forward 10 seconds")
          )
        ),
        div(
          cls := "player-cluster player-cluster-tools",
          button(
            cls := "icon-button tool-button",
            onClick(controller.goHome),
            span(cls := "icon-glyph icon-home"),
            span(cls := "sr-only", "Home")
          ),
          button(
            cls := "icon-button tool-button",
            onClick(controller.openMediaFiles),
            span(cls := "icon-glyph icon-folder"),
            span(cls := "sr-only", "Open Files")
          ),
          button(
            cls := "icon-button tool-button",
            onClick(controller.openUrlModal),
            span(cls := "icon-glyph icon-link"),
            span(cls := "sr-only", "Open URL")
          ),
          button(
            cls <-- state.map(current =>
              List(
                "icon-button",
                "tool-button",
                "menu-trigger-button",
                if current.menuOpen.contains("audio") then "active" else ""
              ).filter(_.nonEmpty)
            ),
            onMouseDown --> (_.evalMap(_.stopPropagation).drain),
            onClick(controller.openMenu("audio")),
            span(cls := "icon-glyph icon-waveform"),
            span(cls := "sr-only", "Audio Tracks")
          ),
          button(
            cls <-- state.map(current =>
              List(
                "icon-button",
                "tool-button",
                "menu-trigger-button",
                if current.menuOpen.contains("subtitles") then "active" else ""
              ).filter(_.nonEmpty)
            ),
            onMouseDown --> (_.evalMap(_.stopPropagation).drain),
            onClick(controller.openMenu("subtitles")),
            span(cls := "icon-glyph icon-subtitles"),
            span(cls := "sr-only", "Subtitles")
          ),
          button(
            cls := "icon-button tool-button",
            onClick(controller.toggleFullscreen),
            span(cls := "icon-glyph icon-fullscreen"),
            span(cls := "sr-only", "Toggle Fullscreen")
          ),
          div(
            cls := "volume-control",
            button(
              cls <-- state.map(current =>
                List(
                  "icon-button",
                  "tool-button",
                  "volume-button",
                  if current.playback.muted || current.playback.volume <= 0.001d then "is-muted" else "is-audible"
                )
              ),
              onClick(controller.toggleMute),
              span(
                cls <-- state.map(current =>
                  List(
                    "icon-glyph",
                    if current.playback.muted || current.playback.volume <= 0.001d then "icon-volume-mute" else "icon-volume"
                  )
                )
              ),
              span(
                cls := "sr-only",
                state.map(current =>
                  if current.playback.muted || current.playback.volume <= 0.001d then "Unmute" else "Mute"
                )
              )
            ),
            input.withSelf { self =>
              (
                cls := "volume-slider",
                tpe := "range",
                minAttr := "0",
                maxAttr := "100",
                stepAttr := "1",
                value <-- state.map(current => (current.playback.volume * 100d).toInt.toString),
                onInput --> (_.evalMap(_ =>
                  self.value.get.flatMap(value =>
                    controller.setVolume(value.toDoubleOption.getOrElse(0d) / 100d)
                  )
                ).drain)
              )
            }
          )
        )
      )
    )

  def audioMenu(state: SignallingRef[IO, AppState], menuState: SignallingRef[IO, MenuSnapshot], controller: MediaPlayerController) =
    div(
      cls <-- state.map(current =>
        List(
          "floating-menu",
          "floating-menu-audio",
          if current.menuOpen.contains("audio") then "menu-visible" else "menu-hidden"
        )
      ),
      onMouseDown --> (_.evalMap(_.stopPropagation).drain),
      h4("Audio Tracks"),
      children <-- menuState.map(_.audioTracks.map { track =>
        button(
          cls := (if track.selected then "menu-item selected" else "menu-item"),
          onMouseDown --> (_.evalMap(_.stopPropagation *> controller.closeMenus *> controller.selectAudio(track.id)).drain),
          track.label
        )
      })
    )

  def subtitleMenu(
      state: SignallingRef[IO, AppState],
      menuState: SignallingRef[IO, MenuSnapshot],
      controller: MediaPlayerController
  ) =
    div(
      cls <-- state.map(current =>
        List(
          "floating-menu",
          "floating-menu-subtitles",
          if current.menuOpen.contains("subtitles") then "menu-visible" else "menu-hidden"
        )
      ),
      onMouseDown --> (_.evalMap(_.stopPropagation).drain),
      h4("Subtitles"),
      children <-- menuState.map { current =>
        val loadSubtitleAction =
          button(
            cls := "menu-item menu-item-secondary",
            onMouseDown --> (_.evalMap(_.stopPropagation *> controller.closeMenus *> controller.openSubtitleDialog).drain),
            "Load Subtitle…"
          )
        val attachedTracks = current.subtitleTracks.map { track =>
          button(
            cls := (if track.selected then "menu-item selected" else "menu-item"),
            onMouseDown --> (_.evalMap(_.stopPropagation *> controller.closeMenus *> controller.selectSubtitle(track.id)).drain),
            track.label
          )
        }
        val candidates = current.subtitleCandidates.map { candidate =>
          button(
            cls := "menu-item menu-item-secondary",
            onMouseDown --> (_.evalMap(_.stopPropagation *> controller.closeMenus *> controller.attachSubtitleCandidate(candidate)).drain),
            s"Attach ${candidate.name}"
          )
        }
        val availableSection =
          if attachedTracks.nonEmpty then List(div(cls := "menu-section-label", "Available Tracks")) ++ attachedTracks
          else List(div(cls := "menu-section-label", "No subtitle tracks yet"))

        val candidateSection =
          if candidates.nonEmpty then
            List(div(cls := "menu-section-label menu-section-label-spaced", "Sidecar Files")) ++ candidates
          else Nil

        loadSubtitleAction :: availableSection ++ candidateSection
      }
    )

  def noticeView(state: SignallingRef[IO, AppState]) =
    div(
      hidden <-- state.map(_.notice.isEmpty),
      cls := "toast-stack",
      div(
        cls := "toast",
        strong(state.map(_.notice.map(_.title).getOrElse(""))),
        span(state.map(_.notice.map(_.message).getOrElse("")))
      )
    )

  def debugConsole(state: SignallingRef[IO, AppState], controller: MediaPlayerController) =
    div(
      hidden <-- state.map(current =>
        !current.debugUiEnabled || current.debugLog.isEmpty || current.screen == Screen.Player
      ),
      cls := "debug-console",
      onClick(controller.copyDebugLog),
      div(cls := "debug-console-title", "Debug Log • Click To Copy"),
      div(
        cls := "debug-console-lines",
        children <-- state.map(_.debugLog.toList.map(line => div(cls := "debug-console-line", line)))
      )
    )

  def urlModal(state: SignallingRef[IO, AppState], controller: MediaPlayerController) =
    div(
      cls <-- state.map(current => List("modal-shell", if current.urlModalOpen then "visible" else "hidden")),
      onClick(controller.closeUrlModal),
      div(
        cls := "modal-card",
        onClick --> (_.evalMap(_.stopPropagation).drain),
        div(cls := "modal-kicker", "Queue A Stream"),
        h2("Open URL"),
        p("Paste a direct media URL, HLS playlist, magnet link, remote .torrent URL, or a page that needs stream extraction."),
        div(
          cls := "modal-field",
          textArea.withSelf { self =>
            (
              idAttr := urlModalInputId,
              placeholder := "https://example.com/video.m3u8 or magnet:?xt=urn:btih:...",
              value <-- state.map(_.urlDraft),
              onInput --> (_.evalMap(_ => self.value.get.flatMap(controller.setUrlDraft)).drain),
              onKeyDown --> (_.evalMap { event =>
                if event.key == "Escape" then
                  event.preventDefault *> controller.closeUrlModal
                else if event.key == "Enter" && (event.metaKey || event.ctrlKey) then
                  event.preventDefault *> controller.submitUrl
                else IO.unit
              }.drain)
            )
          }
        ),
        div(cls := "modal-help", "Magnet links start downloading immediately after you submit, so the sheet closes right away and progress stays visible in the main window."),
        div(
          cls := "modal-actions",
          button(cls := "ghost-button", "Cancel", onClick(controller.closeUrlModal)),
          button(cls := "primary-button", "Open", onClick(controller.submitUrl))
        )
      )
    )
