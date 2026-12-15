package com.voicetxt.reader;

import android.view.MotionEvent;
import android.view.View;
import android.widget.SeekBar;

/** The slider previews a chapter. A pointer cancel must never behave like a release. */
final class ListeningSeek extends SeekBar implements SeekBar.OnSeekBarChangeListener {
  private final MainActivity reader;
  private long duration;
  private String title;
  private boolean touching;

  ListeningSeek(MainActivity reader) {
    super(reader);
    this.reader = reader;
    setMax(1000);
    setOnSeekBarChangeListener(this);
  }

  static int offset(String text, MainActivity.Chapter chapter, float fraction) {
    int wanted = ChapterProgress.position(fraction, chapter.start, chapter.end);
    int at = chapter.start;
    while (at < chapter.end) {
      int end = MainActivity.nextSpeechEnd(text, at, chapter.end);
      if (end > wanted || end <= at) break;
      at = end;
    }
    return Math.min(at, chapter.end - 1);
  }

  @Override public boolean onTouchEvent(MotionEvent event) {
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) touching = true;
    if (action == MotionEvent.ACTION_CANCEL) cancelPreview();
    boolean result = super.onTouchEvent(event);
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touching = false;
    return result;
  }

  @Override public void onStartTrackingTouch(SeekBar bar) {
    int index = reader.chapter;
    if (index < 0 || index >= reader.chapters.size()) return;
    reader.seeking = true;
    reader.seekingChapter = index;
    MainActivity.Chapter chapter = reader.chapters.get(index);
    title = reader.chapterName(chapter);
    duration = ReadingMediaState.estimateDuration(reader.text, chapter.start, chapter.end, reader.rate);
    reader.status.setVisibility(View.GONE);
    reader.progress.setVisibility(View.GONE);
    reader.seekPreview.setVisibility(View.VISIBLE);
    preview(getProgress());
  }

  private void preview(int value) {
    float fraction = value / (float) getMax();
    reader.seekPreview.setText(Math.round(fraction * 100) + "%  ·  ≈"
        + Ui.duration(Math.round(duration * fraction)) + "  ·  " + title);
  }

  @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
    if (!fromUser) return;
    if (reader.seeking) preview(value);
    else if (!touching) reader.seekChapter(reader.chapter, value / (float) getMax());
  }

  @Override public void onStopTrackingTouch(SeekBar bar) {
    if (!reader.seeking) return;
    int index = reader.seekingChapter;
    float fraction = getProgress() / (float) getMax();
    hidePreview();
    reader.seekChapter(index, fraction);
  }

  private void hidePreview() {
    reader.seeking = false;
    reader.seekingChapter = -1;
    reader.seekPreview.setVisibility(View.GONE);
    reader.status.setVisibility(View.VISIBLE);
    reader.progress.setVisibility(View.VISIBLE);
  }

  void cancelPreview() {
    if (!reader.seeking) return;
    hidePreview();
    reader.updateProgress();
  }
}
