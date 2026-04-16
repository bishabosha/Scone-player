package metalsmediaplayer

import calico.*
import calico.html.io.{*, given}
import calico.syntax.*
import cats.kernel.Eq
import cats.effect.{FiberIO, IO, Ref, Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import fs2.concurrent.SignallingRef
import fs2.dom.HtmlElement
import metalsmediaplayer.shared.*
import org.scalajs.dom

import scala.concurrent.duration.{DurationInt, DurationLong}
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

object MediaPlayerApp extends IOWebApp:
  import MediaPlayerDomIds.*
  import MediaPlayerSupport.*
  import MediaPlayerViews.*

  def render: Resource[IO, HtmlElement[IO]] =
    for
      state <- Resource.eval(SignallingRef[IO].of(AppState.initial))
      playlistState <- Resource.eval(SignallingRef[IO].of(AppState.initial.playlist))
      activeIdState <- Resource.eval(SignallingRef[IO].of(AppState.initial.activeId))
      menuState <- Resource.eval(SignallingRef[IO].of(MenuSnapshot.empty))
      noticeDismissRef <- Resource.eval(Ref.of[IO, Option[FiberIO[Unit]]](None))
      chromeHideRef <- Resource.eval(Ref.of[IO, Option[FiberIO[Unit]]](None))
      powerStateRef <- Resource.eval(Ref.of[IO, Option[PlaybackPowerState]](None))
      loadRequestRef <- Resource.eval(Ref.of[IO, Long](0L))
      dispatcher <- Dispatcher.parallel[IO]
      controller = new MediaPlayerController(state, menuState, noticeDismissRef, chromeHideRef, powerStateRef, loadRequestRef, dispatcher)
      _ <- state.discrete
        .map(_.playlist)
        .changesBy(_.map(_.id))(using Eq.fromUniversalEquals)
        .evalMap(playlistState.set)
        .compile
        .drain
        .background
      _ <- state.discrete
        .map(_.activeId)
        .changes(using Eq.fromUniversalEquals)
        .evalMap(activeIdState.set)
        .compile
        .drain
        .background
      _ <- state.discrete
        .map(current =>
          (
            current.screen,
            current.activeId,
            current.playback.active,
            current.playback.loaded,
            current.playback.paused,
            current.playback.ended,
            current.menuOpen,
            current.urlModalOpen,
            current.notice.isDefined,
            current.chromeVisible,
            current.lastInteractionAt
          )
        )
        .changes(using Eq.fromUniversalEquals)
        .evalMap(_ => controller.reconcileChromeAutoHide)
        .compile
        .drain
        .background
      _ <- controller.start
      root <- div(
        cls <-- state.map { current =>
          List(
            "app-shell",
            if current.screen == Screen.Player then "player-mode" else "",
            if current.screen == Screen.Player && !current.chromeVisible then "cursor-hidden" else ""
          ).filter(_.nonEmpty)
        },
        onMouseMove --> (_.evalMap(_ => controller.notePointerActivity).drain),
        onMouseDown --> (_.evalMap(_ => controller.notePointerActivity).drain),
        titleBar(state, controller),
        homeView(state, playlistState, activeIdState, controller),
        playerView(state, menuState, controller),
        noticeView(state),
        debugConsole(state, controller),
        urlModal(state, controller)
      )
    yield root.asInstanceOf[HtmlElement[IO]]
