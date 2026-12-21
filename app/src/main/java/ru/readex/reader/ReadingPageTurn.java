package ru.readex.reader;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.Window;
import android.view.animation.PathInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.webkit.WebView;
import android.widget.FrameLayout;

import java.util.concurrent.CompletableFuture;

@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class ReadingPageTurn extends View {
    private final WebView web;
    private final Window window;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Runnable expire=this::clear;
    private Bitmap previous;
    private LinearGradient shadow;
    private float shadowWidth;
    private ValueAnimator animation;
    private int sequence,active,edge,topInset,textBottom;
    private float progress;
    private float startX,startY,dragX;
    private boolean checkAxis;
    private CompletableFuture<Bitmap> pending;
    private long downAt,moveAt,firstFrame;
    private final Runnable easeIn=this::followFinger;
    private int swipe;
    private boolean tracking,visibleDrag;
    private Boolean accepted;

    ReadingPageTurn(ReaderActivity activity,FrameLayout root,WebView web){
        super(activity);
        this.web=web;
        window=activity.getWindow();
        setVisibility(INVISIBLE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(this,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,0));
    }

    void start(int direction,int edge,float top,float bottom,boolean full){
        // The text underneath is already at its destination during animation.
        // A second tap can start there without waiting for the old shadow.
        if(animation!=null)clear();
        if(active!=0||web.getWidth()<=0||web.getHeight()<=0)return;
        topInset=Math.round(web.getHeight()*Math.max(0f,Math.min(1f,top)));
        textBottom=Math.round(web.getHeight()*Math.max(0f,Math.min(1f,bottom)))-topInset;
        int height=full?web.getHeight():textBottom;
        Bitmap frame=height>0?capture(web,topInset,height):null;
        if(frame==null){
            web.evaluateJavascript("globalThis.completePageTurn?.("+direction+",0)",null);
            return;
        }
        cover(edge,frame);
        web.evaluateJavascript("globalThis.completePageTurn?.("+direction+","+active+")",null);
    }

    private void cover(int edge,Bitmap frame){
        pending=null;
        previous=frame;
        int height=frame.getHeight();
        previous.prepareToDraw();
        this.edge=edge;
        shadowWidth=edge*16*getResources().getDisplayMetrics().density;
        shadow=new LinearGradient(0,0,shadowWidth,0,0x55000000,0x00000000,Shader.TileMode.CLAMP);
        active=++sequence;
        progress=0;
        FrameLayout.LayoutParams layout=(FrameLayout.LayoutParams)getLayoutParams();
        // Toggling GONE or requesting an identical layout would remeasure
        // the reader hierarchy at the start and end of every turn.
        if(layout.topMargin!=topInset||layout.height!=height){
            layout.topMargin=topInset;
            layout.height=height;
            setLayoutParams(layout);
        }
        setVisibility(VISIBLE);
        invalidate();
        postDelayed(expire,1500);
    }

    // WebView still arbitrates selection, direction, reversal and cancellation.
    // Once it has recognised a turn, use the same transient cover as a tap.
    // Motion never crosses the JavaScript bridge on a per-frame basis.
    void touch(MotionEvent event,boolean canCopy){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            pending=null;
            checkAxis=canCopy;
            // Deliver the first displacement without waiting for a batch at
            // vsync. Keep the existing horizontal threshold before PixelCopy.
            if(canCopy)web.requestUnbufferedDispatch(event);
            startY=event.getRawY();
            if(swipe!=0&&Boolean.TRUE.equals(accepted))clear();
            tracking=swipe==0;
            if(tracking){
                startX=dragX=event.getRawX();
                downAt=moveAt=event.getEventTime();
            }
        }else if(tracking){
            if(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP){
                dragX=event.getRawX();
                moveAt=event.getEventTime();
                // Match page-swipe.js. Only overlap a horizontal gesture with
                // preview layout. WebView still decides whether to use the copy.
                if(checkAxis&&action==MotionEvent.ACTION_MOVE){
                    float dx=Math.abs(startX-dragX),dy=Math.abs(startY-event.getRawY());
                    if(Math.max(dx,dy)>=8*getResources().getDisplayMetrics().density){
                        checkAxis=false;
                        if(dx>=1.25f*dy&&canCopy&&active==0&&pending==null)pending=copyPage();
                    }
                }
                if(visibleDrag&&animation==null&&firstFrame==0)followFinger();
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||
                action==MotionEvent.ACTION_POINTER_DOWN){
                tracking=false;
                pending=null;
                if(swipe!=0)postDelayed(expire,1500);
            }
        }
    }

    private void followFinger(){
        if(!visibleDrag||animation!=null)return;
        float next=Math.max(0f,Math.min(1f,edge*(startX-dragX)/previous.getWidth()));
        // The finger has already moved while the next paragraph was laid out.
        // Join its trajectory over the first frames instead of teleporting.
        if(firstFrame!=0){
            long elapsed=android.os.SystemClock.uptimeMillis()-firstFrame;
            if(elapsed<68){
                float scale=Math.min(1f,(elapsed+13f)/Math.max(1,moveAt-downAt));
                next*=scale+(1-scale)*elapsed/68f;
                postOnAnimation(easeIn);
            }else firstFrame=0;
        }
        if(Math.round(next*previous.getWidth())!=Math.round(progress*previous.getWidth())){
            progress=next;
            invalidate();
        }
    }

    private CompletableFuture<Bitmap> copyPage(){
        // The WebView keeps the current page visible until beginDrag().
        // PixelCopy and its consumer both run their callbacks on the UI thread.
        CompletableFuture<Bitmap> result=new CompletableFuture<>();
        int width=web.getWidth(),height=web.getHeight();
        if(width<=0||height<=0||!web.isAttachedToWindow()||!web.isHardwareAccelerated()){
            result.complete(null);
            return result;
        }
        int[] origin=new int[2];
        web.getLocationInWindow(origin);
        int x=origin[0],y=origin[1];
        try{
            Bitmap frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            PixelCopy.request(window,new Rect(x,y,x+width,y+height),frame,status->{
                web.getLocationInWindow(origin);
                boolean valid=status==PixelCopy.SUCCESS&&web.getWidth()==width&&web.getHeight()==height
                    &&origin[0]==x&&origin[1]==y;
                result.complete(valid?frame:null);
            },web.getHandler());
        }catch(IllegalArgumentException|IllegalStateException|OutOfMemoryError failure){
            result.complete(null);
        }
        return result;
    }

    void swipe(int id,int edge){
        if(id<=0||(edge!=1&&edge!=-1)||active!=0||!tracking){
            fallback(id);
            return;
        }
        checkAxis=false;
        if(pending==null)pending=copyPage();
        CompletableFuture<Bitmap> request=pending;
        request.thenAccept(frame->{
            if(!web.isAttachedToWindow())return;
            if(request!=pending||frame==null||!tracking||active!=0||
                frame.getWidth()!=web.getWidth()||frame.getHeight()!=web.getHeight()){
                fallback(id);
                return;
            }
            topInset=0;
            textBottom=frame.getHeight();
            cover(edge,frame);
            beginDrag(id);
        });
    }

    private void fallback(int id){
        web.evaluateJavascript("globalThis.turnCover?.("+id+",false)",null);
    }

    private void beginDrag(int id){
        swipe=id;
        int token=active;
        web.evaluateJavascript("globalThis.turnCover?.("+id+",true)",result->{
            if(token!=active)return;
            if(!"true".equals(result)){
                // WebView has already fallen back to its own animation.
                swipe=0;
                clear();
                return;
            }
            visibleDrag=true;
            firstFrame=android.os.SystemClock.uptimeMillis();
            followFinger();
            if(accepted!=null)settle();
            else if(tracking)removeCallbacks(expire);
        });
    }

    void release(int id,boolean commit){
        if(id!=swipe||id<=0||accepted!=null)return;
        accepted=commit;
        if(visibleDrag)settle();
    }

    private void settle(){
        removeCallbacks(easeIn);
        removeCallbacks(expire);
        postDelayed(expire,1500);
        float end=accepted?1f:0f;
        animation=ValueAnimator.ofFloat(progress,end);
        animation.setDuration(Math.min(230,Math.round(85+155*Math.abs(end-progress))));
        animation.setInterpolator(new PathInterpolator(.2f,.65f,.3f,1f));
        animation.addUpdateListener(a->{progress=(float)a.getAnimatedValue();invalidate();});
        animation.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator animator){
                if(accepted)clear();
                else{
                    // The old page must be live again before uncovering it.
                    int token=active;
                    web.evaluateJavascript("globalThis.turnFinished?.("+swipe+")",result->{
                        if(active!=token)return;
                        web.postVisualStateCallback(token,new WebView.VisualStateCallback(){
                            @Override public void onComplete(long requestId){if(active==token)clear();}
                        });
                    });
                }
            }
        });
        animation.start();
    }

    void ready(int token,boolean changed){
        if(token==0||token!=active||animation!=null)return;
        if(!changed){clear();return;}
        web.postVisualStateCallback(token,new WebView.VisualStateCallback(){
            @Override public void onComplete(long requestId){
                if(active!=token||previous==null)return;
                animation=ValueAnimator.ofFloat(0f,1f);
                animation.setDuration(185);
                animation.setInterpolator(new DecelerateInterpolator(1.35f));
                animation.addUpdateListener(a->{progress=(float)a.getAnimatedValue();invalidate();});
                animation.addListener(new AnimatorListenerAdapter(){
                    @Override public void onAnimationEnd(Animator animator){clear();}
                });
                animation.start();
            }
        });
    }

    static Bitmap capture(WebView web,int topInset,int height){
        try{
            Bitmap bitmap=Bitmap.createBitmap(web.getWidth(),height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);
            canvas.translate(0,-topInset);
            web.draw(canvas);
            return bitmap;
        }catch(RuntimeException|OutOfMemoryError e){return null;}
    }

    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        if(previous==null)return;
        float width=previous.getWidth(),height=previous.getHeight();
        float position=Math.round(-edge*progress*width);
        float boundary=edge>0?width+position:position;
        // The text slides off. The progress bar stays aligned with the live
        // one underneath, with the same moving boundary across both.
        canvas.save();
        canvas.clipRect(0,0,width,textBottom);
        canvas.drawBitmap(previous,position,0,paint);
        canvas.restore();
        if(textBottom<height){
            canvas.save();
            canvas.clipRect(edge>0?0:boundary,textBottom,edge>0?boundary:width,height);
            canvas.drawBitmap(previous,0,0,paint);
            canvas.restore();
        }
        if(progress<=0f)return;
        paint.setColor(Math.round(76*(1f-progress))<<24);
        canvas.drawRect(edge>0?boundary:0,0,edge>0?width:boundary,height,paint);
        paint.setColor(0xff000000);
        canvas.save();
        canvas.translate(boundary,0);
        paint.setShader(shadow);
        canvas.drawRect(Math.min(shadowWidth,0),0,Math.max(shadowWidth,0),height,paint);
        paint.setShader(null);
        canvas.restore();
    }

    void clear(){
        pending=null;
        checkAxis=false;
        removeCallbacks(expire);
        removeCallbacks(easeIn);
        active=0;
        if(swipe!=0){
            web.evaluateJavascript("globalThis.turnFinished?.("+swipe+")",null);
            swipe=0;
            visibleDrag=false;
            accepted=null;
        }
        if(animation!=null){animation.removeAllListeners();animation.cancel();animation=null;}
        previous=null;
        setVisibility(INVISIBLE);
    }
}
