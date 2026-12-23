package ru.readex.reader;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.provider.DocumentsContract;
import android.text.*;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.text.Collator;

public class LibraryActivity extends Surface {
    static final String PREFERENCES="LibraryActivity";
    private static final int PICK=20, ACCESS=21, READ_BOOK=22, PICK_EXCLUDED_FOLDER=23, EXPORT_NOTES=24, PICK_BOOK_FOLDER=25, TRANSFER=26, PICK_REPLACEMENT=27;
    private static final String CHANGE_LAUNCHER_ICON="change-launcher-icon";
    private static final int CATALOG_REVISION=5;
    private static final int GUIDED_DELETES=3;
    private static final long PASSIVE_SCAN_INTERVAL=60_000;
    private static final int COLLECTION_ANIMATION_MS=115;
    private static final int[] SORT_OPTIONS={R.string.sort_activity,R.string.by_title,R.string.by_author,R.string.by_file_date,R.string.by_added_date};
    private enum StartScreen {
        LAST(R.string.last_screen), LIBRARY(R.string.library), BOOK(R.string.last_book), PROGRESS(R.string.start_in_progress);
        final int label;
        StartScreen(int label){this.label=label;}
    }
    private StartScreen startScreen(){
        String saved=getPreferences(0).getString("start-screen",null);
        for(StartScreen option:StartScreen.values())if(option.name().equals(saved))return option;
        return StartScreen.LAST;
    }
    private enum LibraryMode {
        DETAILS(R.string.library_view_details), COVERS(R.string.library_view_covers), COMPACT(R.string.library_view_compact);
        final int label;
        LibraryMode(int label){this.label=label;}
        static LibraryMode read(String value){
            for(LibraryMode mode:values())if(mode.name().equals(value))return mode;
            return DETAILS;
        }
    }
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService shareWorker=Executors.newSingleThreadExecutor();
    private final ExecutorService sampleWorker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable passiveScan=this::runPassiveScan;
    private boolean typing,scrollingBooks;
    private final Runnable applySearch=()->{
        if(typing&&!scrollingBooks)filterFromInput();
    };
    private void filterFromInput(){
        filter();
        list.setSelection(0);
    }
    private long transferRevision;
    private List<Book> catalog=new ArrayList<>(), shown=new ArrayList<>();
    private final List<LibraryRow> topLevelRows=new ArrayList<>();
    private final List<LibraryRow> libraryRows=new ArrayList<>();
    private final Map<String,List<Book>> rowFiles=new HashMap<>();
    private final Map<String,Book> sourceBooks=new HashMap<>();
    private final LinkedHashMap<String,Book> opened=new LinkedHashMap<>();
    private Map<String,String> downloadPaths=Collections.emptyMap();
    private Map<String,String> openedCopies=Collections.emptyMap();
    private int copyRequest;
    private static final int PICK_COVER=28;
    private CoverEdit coverEdit;
    private EditText query;
    private TextView headingTitle,status,empty,selectionTitle;
    private LaunchScreen openingBook;
    private Button shelfNotice;
    private final Runnable dismissNotice=()->shelfNotice.setVisibility(View.GONE);
    private Button firstScan;
    private AlertDialog firstFormats;
    private View emptyActions;
    private Button scanOptions;
    private Button onlineSearch,insideBooks;
    private TextSearchDialog textSearch;
    private LinearLayout searchBar,summary;
    private ImageButton librarySettings,sortButton,backButton,shareSelectionButton,selectionMenu;
    private View updateBadge;
    private PackageInfo installedApp;
    private boolean websiteUpdates;
    private final SharedPreferences.OnSharedPreferenceChangeListener updateChanged=(prefs,key)->{
        if(AppUpdates.LATEST_CODE.equals(key))syncUpdateBadge();
    };
    private ListView list;
    private LibraryRefreshLayout refreshLayout;
    private LinearLayout heading,selectionBar;
    private int sortOrder;
    enum StatusFilter {
        ALL(R.string.filter_all), NEW(R.string.filter_new), READING(R.string.in_progress), FINISHED(R.string.filter_finished);
        final int label;
        StatusFilter(int label){this.label=label;}
        boolean accepts(int progress){
            switch(this){
                case NEW:return progress<0;
                case READING:return progress>=0&&progress<100;
                case FINISHED:return progress>=100;
                default:return true;
            }
        }
    }
    private SmartShelves smart;
    private LibraryFolders smartFolders;
    private StatusFilter parentStatus=StatusFilter.ALL;
    private StatusFilter statusFilter=StatusFilter.ALL;
    private boolean filtered(){return statusFilter!=StatusFilter.ALL;}
    private boolean filterByProgress(){
        if(filtered()||SmartShelves.isSmart(shelfKey))return true;
        if(inLibrary())for(SmartShelves.Rule rule:smart.rules.values())
            if(rule.pinned&&(rule.status!=StatusFilter.ALL||rule.days>0))return true;
        return false;
    }
    private void setStatusFilter(StatusFilter value){
        if(value==statusFilter)return;
        statusFilter=value;
        filter();
        list.setSelection(0);
    }
    private void openNetworkSearch(){
        hideKeyboard();query.clearFocus();
        LibrarySettings sources=new LibrarySettings(true);
        sources.directSearch=true;
        sources.show();
    }

    private void chooseStatus(){
        hideKeyboard();query.clearFocus();
        BookActions menu=new BookActions(getString(R.string.library),false);
        SmartShelves.Rule active=smart.rules.get(shelfKey);
        if(active==null||active.status==StatusFilter.ALL)for(StatusFilter value:StatusFilter.values())
            menu.choice(getString(value.label),value==statusFilter,()->setStatusFilter(value));
        if(!selecting()){
            if(inLibrary()){
                settingsDivider(menu.rows);
                menu.add(getString(R.string.folder_view),this::browseFolders);
                menu.add(getString(R.string.archive),this::openArchive);
                if(!shown.isEmpty()&&statusFilter!=StatusFilter.FINISHED)
                    menu.add(getString(R.string.random_book),this::suggestBook);
                if(smart.rules.isEmpty())menu.add(getString(searching||filtered()?R.string.smart_save:R.string.smart_create),()->editSmart(null));
                else menu.add(getString(R.string.smart_shelves),()->{
                    BookActions shelves=new BookActions(getString(R.string.smart_shelves),false);
                    shelves.add(getString(searching||filtered()?R.string.smart_save:R.string.smart_create),()->editSmart(null));
                    for(SmartShelves.Rule rule:smart.rules.values()){
                        LinearLayout line=new LinearLayout(this);
                        line.setGravity(Gravity.CENTER_VERTICAL);
                        Button open=settingsLink(line,R.string.smart_shelf,()->{shelves.sheet.dismiss();openSmart(rule);});
                        open.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
                        open.setText(rule.name);
                        ImageButton actions=iconButton(R.drawable.library_more,getString(R.string.smart_actions,rule.name),null);
                        actions.setOnClickListener(v->smartActions(v,rule,shelves.sheet::dismiss));
                        line.addView(actions,dp(48),dp(48));
                        shelves.rows.addView(line);
                    }
                    shelves.show();
                });
            }
        }
        menu.show();
    }
    private LibraryMode libraryMode;
    private int coverColumns;
    private boolean sortDescending;
    private CatalogRules rules;
    private ExclusionEditor exclusions;
    private BookAdapter adapter;
    private CoverLoader covers;
    private boolean coversHadAccess;
    private LibraryShelves shelves;
    private Set<String> cloudCopies=Collections.emptySet();
    private boolean hasCloudCopy(Book book){
        if(!cloudCopies.isEmpty())for(Book copy:rowFiles.get(book.identity))
            if(cloudCopies.contains(CloudLibrary.stamp(copy)))return true;
        return false;
    }
    private List<CloudLibrary.Remote> cloudBooks=Collections.emptyList();
    private org.json.JSONObject catalogGroups=new org.json.JSONObject(),catalogLabels=new org.json.JSONObject();
    private String downloading;
    private final CloudDownloads cloudDownloads=new CloudDownloads(this);
    private Button downloadSeriesButton;
    private boolean missingVolumes;
    private final SharedPreferences.OnSharedPreferenceChangeListener cloudChanged=(prefs,key)->{
        if(CatalogState.REMOVED.equals(key)&&this.resumed)refreshTransferredState();
        if(CloudLibrary.SYNCED.equals(key)&&this.resumed&&!this.opened.isEmpty())refreshOpenedCopies();
        if(CloudLibrary.PROGRESS.equals(key)||CloudLibrary.LIST.equals(key)||CatalogState.GROUPS.equals(key)||CatalogState.TITLES.equals(key)||CloudLibrary.REMOTE.equals(key)||CloudLibrary.SYNCED.equals(key)||CloudLibrary.CATALOG.equals(key)||"base-shelves".equals(key))refreshCloud();
    };
    private void refreshCloud(){
        if(!resumed||isDestroyed())return;
        SharedPreferences p=CloudSync.prefs(this);
        cloudBooks=CloudLibrary.available(p);
        boolean active=p.contains(CloudSync.TYPE)&&CloudLibrary.listed(p);
        catalogGroups=active?CatalogState.read(p,CatalogState.GROUPS):new org.json.JSONObject();
        catalogLabels=active?CatalogState.read(p,CatalogState.TITLES):new org.json.JSONObject();
        cloudCopies=active?
            p.getStringSet(CloudLibrary.SYNCED,Collections.emptySet()):Collections.emptySet();
        shelves=new LibraryShelves(this);
        LibraryAnchor anchor=captureAnchor();
        filter();
        restoreAnchor(anchor,true);
    }
    private String volumeLabel(Book book,boolean inSeries){
        if(!inSeries||book.volume<=0)return "";
        return getString(R.string.volume_number,java.text.NumberFormat.getInstance(
            getResources().getConfiguration().getLocales().get(0)).format(book.volume))+" — ";
    }
    private String cloudLabel(Book book){
        CloudLibrary.Remote item=(CloudLibrary.Remote)book;
        if(book.identity.equals(downloading))return getString(R.string.sync_downloading);
        String label=item.downloadable?CloudStorage.size(this,item.size):getString(R.string.catalog_only);
        return item.progress>0?item.progress+"%, "+label:label;
    }
    private String cloudDescription(Book book,String label){
        String action=book.identity.equals(downloading)||!((CloudLibrary.Remote)book).downloadable?label:getString(R.string.sync_cloud_download,label);
        return book.displayTitle()+", "+(book.author.isEmpty()?"":book.author+", ")+book.type()+", "+action;
    }
    private void download(CloudLibrary.Remote book){
        if(downloading!=null)return;
        downloading=book.identity;
        adapter.notifyDataSetChanged();
        CloudSync.download(this,book,()->resumed&&!readerInFlight&&!isDestroyed(),(local,problem)->{
            downloading=null;
            if(isDestroyed()||isFinishing())return;
            if(local!=null){
                List<Book> updated=new ArrayList<>(catalog);
                if(updated.stream().noneMatch(b->b.identity.equals(local.identity)))updated.add(local);
                catalog=updated;
                transferRevision=LibraryTransfer.revision(this);
            }
            refreshCloud();
            if(!resumed||readerInFlight)return;
            if(local!=null)open(local,true);
            else Toast.makeText(this,problem,Toast.LENGTH_LONG).show();
        });
    }
    private BookEdits bookEdits;
    private ReadingSession readingSession;
    private Book missingReading;
    private static final int PICK_EDITION=82;
    private Book editionSource;
    private EditionSession editionSession;
    private boolean pickingReplacement;
    private ReadingStatus readingStatus;
    private WinterDecor winter;
    private BookTreeSources bookFolders;
    private final Runnable refreshStatus=()->{
        if(adapter==null||isDestroyed())return;
        if(filterByProgress())filter();else adapter.notifyDataSetChanged();
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener readingStatusChanged=(prefs,key)->{
        // A batch edit emits several preference notifications for every book.
        main.removeCallbacks(refreshStatus);
        main.post(refreshStatus);
    };
    private int openRequest;
    private String missingShortcut;
    private Intent pendingShortcut;
    private boolean readerInFlight;
    private final Map<String,Boolean> searchExpansion=new HashMap<>();
    private String expansionQuery="";
    private final Set<String> selection=new LinkedHashSet<>();
    private int collectionAnimation;
    private String libraryQuery="";
    private String shelfKey,shelfTitle;
    private LibraryFolders folderIndex;
    private String folderPath="";
    private List<LibraryFolders.Row> folders=Collections.emptyList();
    private final Map<String,LibraryAnchor> folderAnchors=new HashMap<>();
    private boolean browsingFolders(){return "folders".equals(shelfKey);}
    private LinearLayout libraryTools;
    private ImageButton smartMenu;
    private TextView shelfLabel;
    private Button randomBook;
    private final Map<String,Integer> queueNumbers=new HashMap<>();
    private LibraryAnchor libraryAnchor;
    private boolean archiveScope, deleting, showCopies, groupSeries, groupShelves, searching;
    private boolean scanning,indexed,scanProgress,catalogReady,resumed,rescanRequested,downloadsChanged,entryScanPending;
    private boolean openedOrderChanged,sharing;
    private String pendingNextVolume;
    private String pendingNotesFile;
    private FileObserver downloadsObserver;
    private String error="";
    private BookIndex.Report scanReport=new BookIndex.Report();
    private Button selectAll;
    private ImageButton selectionBack;

    @Override public SharedPreferences getPreferences(int mode){
        // Launcher aliases share the preferences stored under the original activity name.
        return getSharedPreferences(PREFERENCES,mode);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // Also handle upgrades where Android did not deliver MY_PACKAGE_REPLACED.
        BookTreeSources.retireScheduledBackup(this);
        if(state!=null)pendingNotesFile=state.getString("notes-file");
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::leaveLibrary);
        covers=new CoverLoader(this);
        coversHadAccess=hasAccess();
        shelves=new LibraryShelves(this);
        smart=new SmartShelves(getPreferences(0));
        transferRevision=LibraryTransfer.revision(this);
        bookEdits=new BookEdits(this);
        readingSession=new ReadingSession(this);
        readingStatus=new ReadingStatus(this);
        bookFolders=new BookTreeSources(this);
        rules=CatalogRules.load(this);
        loadLibraryOrder();
        sortOrder=Math.max(0,Math.min(SORT_OPTIONS.length-1,getPreferences(0).getInt("sort",0)));
        sortDescending=getPreferences(0).getBoolean("sort-descending",defaultDescending(sortOrder));
        showCopies=getPreferences(0).getBoolean("show-copies",false);
        groupSeries=getPreferences(0).getBoolean("group-series",true);
        groupShelves=getPreferences(0).getBoolean("group-shelves",true);
        libraryMode=LibraryMode.read(getPreferences(0).getString("library-view",null));
        coverColumns=coverColumns(dp(getResources().getConfiguration().screenWidthDp));
        Set<Uri> readableUris=BookTreeSources.readGrants(getContentResolver());
        Book lastOpened=null;
        try {
            JSONArray a=new JSONArray(getPreferences(0).getString("opened","[]"));
            for(int i=0;i<a.length();i++) {
                Book b=Book.read(a.getJSONArray(i));
                if(i==0)lastOpened=b;
                if(b.isDocument()?BookTreeSources.canRead(readableUris,Uri.parse(b.location)):!hasAccess()||new File(b.location).isFile())
                    opened.putIfAbsent(b.identity,b);
            }
        } catch(JSONException ignored) {}
        indexed=getPreferences(0).getBoolean("indexed",false);
        FrameLayout root=new FrameLayout(this);
        LinearLayout shell=new LinearLayout(this);shell.setOrientation(LinearLayout.VERTICAL);
        winter=new WinterDecor(this,shell);
        root.addView(winter,new FrameLayout.LayoutParams(-1,-1));
        root.addView(shell,new FrameLayout.LayoutParams(-1,-1));
        shelfNotice=button("",true,null);
        shelfNotice.setVisibility(View.GONE);
        shelfNotice.setMinHeight(dp(48));
        shelfNotice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams noticeBox=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        noticeBox.setMargins(dp(12),0,dp(12),dp(14));
        root.addView(shelfNotice,noticeBox);
        openingBook=openingBookScreen();
        openingBook.setVisibility(View.GONE);
        root.addView(openingBook,new FrameLayout.LayoutParams(-1,-1));
        mount(root);
        LinearLayout page=new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL); page.setPadding(0,dp(3),0,0);
        shell.addView(page,-1,-1);
        FrameLayout topBar=new FrameLayout(this);
        heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);
        // The row height includes the gap below the 48 dp touch targets.
        backButton=iconButton(R.drawable.library_back,getString(R.string.back_to_library),this::leaveScope);
        backButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams backBox=new LinearLayout.LayoutParams(dp(48),dp(48));
        backBox.rightMargin=dp(8);heading.addView(backButton,backBox);
        headingTitle=label(getString(R.string.library),26,INK);themedText(headingTitle,INK,Typeface.BOLD);
        headingTitle.setPaddingRelative(0,0,dp(8),0);
        headingTitle.setSingleLine();headingTitle.setHorizontallyScrolling(false);headingTitle.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(headingTitle,new LinearLayout.LayoutParams(0,-2,1));
        headingTitle.setAutoSizeTextTypeUniformWithConfiguration(12,26,1,android.util.TypedValue.COMPLEX_UNIT_DIP);
        libraryTools=new LinearLayout(this);
        heading.addView(libraryTools,new LinearLayout.LayoutParams(-2,-2));
        smartMenu=iconButton(R.drawable.library_more,getString(R.string.smart_shelf),()->{
            SmartShelves.Rule rule=smart.rules.get(shelfKey);
            if(rule!=null)smartActions(smartMenu,rule,()->{});
        });
        smartMenu.setVisibility(View.GONE);
        heading.addView(smartMenu,dp(48),dp(48));
        ImageButton notes=iconButton(R.drawable.library_notes,getString(R.string.reader_collection),this::showLibraryNotes);
        LinearLayout.LayoutParams notesBox=new LinearLayout.LayoutParams(dp(48),dp(48));
        notesBox.setMarginEnd(dp(6));
        libraryTools.addView(notes,notesBox);
        ImageButton pick=iconButton(R.drawable.library_add_books,getString(R.string.book_sources),this::showSources);
        libraryTools.addView(pick,new LinearLayout.LayoutParams(dp(48),dp(48)));
        librarySettings=iconButton(R.drawable.library_settings,getString(R.string.library_settings),this::showLibrarySettings);
        FrameLayout settingsControl=new FrameLayout(this);
        settingsControl.addView(librarySettings,new FrameLayout.LayoutParams(-1,-1));
        updateBadge=new View(this);
        updateBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bindAppearance(updateBadge,a->{
            GradientDrawable dot=new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(a.accent);
            updateBadge.setBackground(dot);
        });
        FrameLayout.LayoutParams badgeBox=new FrameLayout.LayoutParams(dp(7),dp(7),Gravity.TOP|Gravity.END);
        badgeBox.topMargin=dp(6);badgeBox.setMarginEnd(dp(6));
        settingsControl.addView(updateBadge,badgeBox);
        LinearLayout.LayoutParams settingsBox=new LinearLayout.LayoutParams(dp(48),dp(48));
        settingsBox.leftMargin=dp(6);libraryTools.addView(settingsControl,settingsBox);
        websiteUpdates=AppUpdates.supportsWebsiteUpdates(this);
        try { installedApp=getPackageManager().getPackageInfo(getPackageName(),0); }
        catch(PackageManager.NameNotFoundException ignored){}
        syncUpdateBadge();
        topBar.addView(heading,new FrameLayout.LayoutParams(-1,-1));
        selectionBar=new LinearLayout(this);selectionBar.setGravity(Gravity.CENTER_VERTICAL);
        selectionBar.setPadding(0,0,0,dp(4));
        selectionBack=iconButton(R.drawable.library_back,getString(R.string.back_to_library),this::leaveScope);
        LinearLayout.LayoutParams selectionBackBox=new LinearLayout.LayoutParams(dp(48),dp(48));
        selectionBackBox.setMarginEnd(dp(6));selectionBar.addView(selectionBack,selectionBackBox);
        selectionBar.addView(iconButton(R.drawable.library_close,getString(R.string.clear_selection),this::clearSelection),
            new LinearLayout.LayoutParams(dp(48),dp(48)));
        selectionTitle=label("",16,INK);themedText(selectionTitle,INK,Typeface.BOLD);
        selectionTitle.setMaxLines(2);selectionTitle.setEllipsize(TextUtils.TruncateAt.END);
        selectionTitle.setPadding(dp(8),0,dp(6),0);
        selectionTitle.setIncludeFontPadding(false);
        selectionTitle.setAutoSizeTextTypeUniformWithConfiguration(11,Math.max(16,Math.round(
            16*getResources().getConfiguration().fontScale)),1,android.util.TypedValue.COMPLEX_UNIT_DIP);
        selectionBar.addView(selectionTitle,new LinearLayout.LayoutParams(0,dp(44),1));
        selectionTitle.setGravity(Gravity.CENTER_VERTICAL);
        shareSelectionButton=iconButton(R.drawable.library_share,getString(R.string.share_selection),this::shareSelection);
        selectionBar.addView(shareSelectionButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        selectionMenu=iconButton(R.drawable.library_more,getString(R.string.selection_actions),this::showSelectionActions);
        LinearLayout.LayoutParams menuBox=new LinearLayout.LayoutParams(dp(48),dp(48));
        menuBox.leftMargin=dp(6);selectionBar.addView(selectionMenu,menuBox);
        selectionBar.setVisibility(View.GONE);
        topBar.addView(selectionBar,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout.LayoutParams headerBox=insetLibraryRow(dp(48));
        headerBox.bottomMargin=dp(6);
        page.addView(topBar,headerBox);
        query=new EditText(this); query.setSingleLine(true); query.setTextSize(15); query.setHint(getResources().getConfiguration().fontScale>1.35f?R.string.search_short:R.string.library_search_hint);
        themedText(query,INK,Typeface.NORMAL);query.setBackgroundColor(Color.TRANSPARENT);
        query.setPadding(dp(14),0,dp(8),0);
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((view,action,event)->{
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;
            if(typing)filterFromInput();
            hideKeyboard();query.clearFocus();return true;
        });
        LinearLayout searchBox=new LinearLayout(this);searchBox.setGravity(Gravity.CENTER_VERTICAL);
        bindAppearance(searchBox,a->searchBox.setBackground(shape(a.control,12)));
        searchBox.addView(query,new LinearLayout.LayoutParams(0,-1,1));
        Button clearSearch=toolbarButton("×",getString(R.string.clear_search),()->query.setText(""));
        searchBox.addView(clearSearch,new LinearLayout.LayoutParams(dp(48),dp(48)));
        clearSearch.setVisibility(View.GONE);
        searchBar=new LinearLayout(this);
        searchBar.addView(searchBox,new LinearLayout.LayoutParams(0,dp(50),1));
        sortButton=iconButton(R.drawable.library_sort,getString(R.string.sort),this::chooseSort);
        LinearLayout.LayoutParams sortBox=new LinearLayout.LayoutParams(dp(50),dp(50));
        sortBox.leftMargin=dp(8);searchBar.addView(sortButton,sortBox);
        page.addView(searchBar,insetLibraryRow(-2));
        summary=new LinearLayout(this);summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setBaselineAligned(false);
        randomBook=new Button(this,null,android.R.attr.borderlessButtonStyle);
        randomBook.setAllCaps(false);randomBook.setText(R.string.random_book);
        randomBook.setContentDescription(getString(R.string.random_unread));
        randomBook.setTextSize(14);randomBook.setPadding(0,0,dp(12),0);
        randomBook.setMinHeight(0);randomBook.setMinimumHeight(0);
        themedText(randomBook,GREEN,Typeface.BOLD);
        randomBook.setOnClickListener(v->suggestBook());
        summary.addView(randomBook,new LinearLayout.LayoutParams(-2,-1));
        shelfLabel=label("",13,MUTED);
        shelfLabel.setVisibility(View.GONE);
        summary.addView(shelfLabel,new LinearLayout.LayoutParams(-2,-2));
        downloadSeriesButton=new Button(this,null,android.R.attr.borderlessButtonStyle);
        downloadSeriesButton.setAllCaps(false);
        downloadSeriesButton.setText(R.string.sync_download_all);
        downloadSeriesButton.setMinWidth(0);
        downloadSeriesButton.setMinHeight(0);
        downloadSeriesButton.setPadding(0,0,dp(6),0);
        downloadSeriesButton.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        themedText(downloadSeriesButton,GREEN,Typeface.BOLD);
        downloadSeriesButton.setVisibility(View.GONE);
        downloadSeriesButton.setOnClickListener(v->{
            if(seriesShelf())downloadSeries(shelfKey.substring("series:".length()),shelfTitle);
        });
        summary.addView(downloadSeriesButton,new LinearLayout.LayoutParams(-2,-1));
        selectAll=new Button(this,null,android.R.attr.borderlessButtonStyle);
        selectAll.setAllCaps(false);
        selectAll.setTextSize(14);
        selectAll.setMinHeight(0);
        selectAll.setMinimumHeight(0);
        selectAll.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        themedText(selectAll,GREEN,Typeface.BOLD);
        selectAll.setPadding(0,0,dp(8),0);
        selectAll.setOnClickListener(v->toggleAllShown());
        summary.addView(selectAll,new LinearLayout.LayoutParams(-2,-1));
        insideBooks=new Button(this,null,android.R.attr.borderlessButtonStyle);
        insideBooks.setAllCaps(false);
        insideBooks.setText(R.string.text_search_books);
        insideBooks.setPadding(0,0,dp(8),0);
        insideBooks.setOnClickListener(v->searchInsideBooks());
        themedText(insideBooks,GREEN,Typeface.BOLD);
        summary.addView(insideBooks,new LinearLayout.LayoutParams(-2,-1));
        status=label("",13,MUTED);status.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        status.setPadding(dp(8),0,0,0);
        status.setOnClickListener(v->chooseStatus());
        status.setTooltipText(getString(R.string.library));
        summary.addView(status,new LinearLayout.LayoutParams(0,-1,1));
        float summaryScale=Math.max(1f,Math.min(1.35f,getResources().getConfiguration().fontScale));
        for(TextView control:new TextView[]{randomBook,selectAll,shelfLabel,downloadSeriesButton,insideBooks}){
            control.setSingleLine();
            control.setMaxWidth(getResources().getDisplayMetrics().widthPixels/2);
            control.setEllipsize(TextUtils.TruncateAt.END);
            control.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,(control==shelfLabel?13:14)*summaryScale);
        }
        status.setAutoSizeTextTypeUniformWithConfiguration(11,Math.round(14*summaryScale),1,android.util.TypedValue.COMPLEX_UNIT_DIP);
        status.setMaxLines(2);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setEllipsize(TextUtils.TruncateAt.END);
        page.addView(summary,insetLibraryRow(dp(summaryScale>1.15f?56:48)));
        list=new ListView(this);
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScrollStateChanged(AbsListView view,int state){
                scrollingBooks=state!=SCROLL_STATE_IDLE;
                winter.scrolling(scrollingBooks);
                if(!scrollingBooks&&typing)main.post(applySearch);
            }
            @Override public void onScroll(AbsListView view,int first,int count,int total){
                if(adapter!=null)adapter.prefetch(first,count);
            }
        });
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        updateListDivider();
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        ScrollView emptyState=new ScrollView(this);emptyState.setFillViewport(true);
        emptyState.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout emptyBody=new LinearLayout(this);emptyBody.setOrientation(LinearLayout.VERTICAL);
        emptyBody.setGravity(Gravity.CENTER);emptyBody.setPadding(dp(20),dp(10),dp(20),dp(10));
        empty=label("",16,MUTED);empty.setGravity(Gravity.CENTER);
        emptyBody.addView(empty);
        scanOptions=button(getString(R.string.check_formats),false,v->{
            LibrarySettings settings=new LibrarySettings();
            settings.show();
            settings.showScanSettings();
        });
        scanOptions.setVisibility(View.GONE);
        scanOptions.setMinHeight(dp(48));
        LinearLayout actions=new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setGravity(Gravity.CENTER);
        emptyActions=actions;
        firstScan=button(getString(R.string.scan_find),true,v->{
            if(scanOptions.getVisibility()==View.VISIBLE)requestScan();else searchDevice();
        });
        Button network=button(getString(R.string.net_find),false,v->openNetworkSearch());
        bindAppearance(network,a->network.setBackground(buttonBackground(Color.TRANSPARENT,a.pressed,10)));
        for(Button action:new Button[]{firstScan,
            button(getString(R.string.choose_book_folder),false,v->pickBookFolder()),
            button(getString(R.string.open_file),false,v->pickFile()),network}){
            action.setMinHeight(dp(48));
            action.setPadding(dp(14),dp(10),dp(14),dp(10));
            LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(-1,-2);
            layout.topMargin=dp(6);
            actions.addView(action,layout);
        }
        actions.addView(scanOptions,1,new LinearLayout.LayoutParams(-1,-2));
        ((LinearLayout.LayoutParams)scanOptions.getLayoutParams()).topMargin=dp(6);
        LinearLayout.LayoutParams scanBox=new LinearLayout.LayoutParams(-2,-2);scanBox.topMargin=dp(14);
        emptyBody.addView(actions,scanBox);
        onlineSearch=button(getString(R.string.net_repeat_query),false,v->openNetworkSearch());
        onlineSearch.setMinHeight(dp(48));
        LinearLayout.LayoutParams onlineBox=new LinearLayout.LayoutParams(-2,-2);
        onlineBox.topMargin=dp(6);
        emptyBody.addView(onlineSearch,onlineBox);
        emptyState.addView(emptyBody,new FrameLayout.LayoutParams(-1,-2));
        refreshLayout=new LibraryRefreshLayout(this,list,emptyState,()->!scanProgress&&!deleting&&!selecting()&&
            (!emptyState.isShown()||!emptyState.canScrollVertically(-1)),this::requestScan);
        page.addView(refreshLayout,new LinearLayout.LayoutParams(-1,0,1));
        list.setEmptyView(emptyState);adapter=new BookAdapter();list.setAdapter(adapter);
        list.setOnItemClickListener((parent,v,pos,id)->{
            if(pos<folders.size()){openFolder(folders.get(pos));return;}
            if(libraryMode!=LibraryMode.COVERS)activateLibraryRow(adapter.getItem(pos),false);
        });
        list.setOnItemLongClickListener((parent,v,pos,id)->{
            if(pos<folders.size())return false;
            if(libraryMode!=LibraryMode.COVERS)activateLibraryRow(adapter.getItem(pos),true);
            return true;
        });
        list.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            if(right-left!=oldRight-oldLeft)list.post(this::adaptCoverColumns);
        });
        LibraryAnchor savedAnchor=restoreLibraryView(state);
        clearSearch.setVisibility(query.length()==0?View.GONE:View.VISIBLE);
        query.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int c,int f){}
            public void afterTextChanged(Editable e){}
            public void onTextChanged(CharSequence s,int a,int before,int count){
                clearSearch.setVisibility(s.length()>0?View.VISIBLE:View.GONE);
                if(!query.hasFocus()||s.length()==0){filterFromInput();return;}
                typing=true;
                main.removeCallbacks(applySearch);
                main.postDelayed(applySearch,160);
            }
        });
        page.setFocusableInTouchMode(true); page.requestFocus(); filter();
        List<Book> startupFiles=new ArrayList<>(opened.values());
        worker.execute(()->{
            Map<String,String> paths=BookIndex.downloadPaths(this,startupFiles);
            List<Book> books=BookIndex.load(this);
            boolean granted=hasAccess();
            Set<Uri> grants=BookTreeSources.readGrants(getContentResolver());
            boolean missing=books.removeIf(book->book.isDocument()? !BookTreeSources.canRead(grants,Uri.parse(book.location)):
                (granted&&!new File(book.location).isFile())||BookIndex.missingLocalCopy(this,book));
            addTransferredBooks(books);
            runOnUiThread(()->{
                if(isDestroyed())return;
                catalog=books;downloadPaths=paths;catalogReady=true;
                if(CloudSync.prefs(this).contains(CatalogState.REMOVED))refreshTransferredState();
                // Restore the widget actions if Android discarded its RemoteViews on force-stop.
                ContinueWidget.refresh(this);
                refreshOpenedCopies();
                ArrayList<String> savedSelection=state==null?null:state.getStringArrayList("library-selection");
                if(savedSelection!=null)selection.addAll(savedSelection);
                filter();
                restoreAnchor(savedAnchor,true);
                if(pendingShortcut!=null){
                    Intent shortcut=pendingShortcut;
                    pendingShortcut=null;
                    launchShortcut(shortcut);
                }else if(pendingNextVolume!=null){
                    String identity=pendingNextVolume;
                    pendingNextVolume=null;
                    openNextVolume(identity);
                }
                if(rescanRequested){rescanRequested=false;scan(false);}
                else if(indexed&&granted&&(missing||getPreferences(0).getInt("catalog-revision",0)<CATALOG_REVISION))scan(true);
                else refreshOnReturn();
            });
            BookDiscovery.seed(this,books);
        });
        if(state==null){
            Intent file=BookOpenActivity.bookIntent(getIntent());
            if(new ComponentName(this,LibraryIconSettingsActivity.class).equals(getIntent().getComponent())&&
                getIntent().getStringExtra(CHANGE_LAUNCHER_ICON)!=null)completeLauncherIconChange();
            else if(BookShortcuts.isShortcut(getIntent())||ContinueWidget.requested(getIntent()))launchShortcut(getIntent());
            else if(file!=null)accept(file);
            else if(Intent.ACTION_MAIN.equals(getIntent().getAction())&&isTaskRoot()){
                LaunchScreen.enterLibrary(this,root,openingBook);
                switch(startScreen()){
                    case LAST: restoreReadingSession(readableUris);break;
                    case BOOK:
                        if(lastOpened!=null)resumeBook(lastOpened,readableUris,false);
                        break;
                    case PROGRESS:
                        statusFilter=StatusFilter.READING;
                        break;
                    case LIBRARY: break;
                }
            }
        }else{
            missingShortcut=state.getString("missing-shortcut");
            if(state.getBoolean("pending-shortcut"))launchShortcut(getIntent());
            pickingReplacement=state.getBoolean("picking-replacement");
            try{
                if(state.containsKey("missing-reading"))missingReading=Book.read(new JSONArray(state.getString("missing-reading")));
                if(state.containsKey("edition-source"))editionSource=Book.read(new JSONArray(state.getString("edition-source")));
            }catch(JSONException ignored){}
            if(missingReading!=null&&!pickingReplacement)offerReadingRecovery();
            if(state.containsKey("exclusion-extensions"))
                editRules(new CatalogRules(state.getString("exclusion-extensions",""),state.getString("exclusion-folders","")));
        }
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putString("notes-file",pendingNotesFile);
        state.putString("missing-shortcut",missingShortcut);
        state.putBoolean("pending-shortcut",pendingShortcut!=null||shortcutOpening);
        state.putInt("reading-filter",statusFilter.ordinal());
        state.putInt("parent-filter",parentStatus.ordinal());
        state.putString("library-search",query.getText().toString());
        state.putString("library-parent-search",libraryQuery);
        state.putBoolean("library-archive",archiveScope);
        state.putString("library-shelf",shelfKey);
        if(browsingFolders()){
            state.putString("folder-path",folderPath);
            Bundle parents=new Bundle();
            folderAnchors.forEach((path,item)->parents.putBundle(path,item.save()));
            state.putBundle("folder-anchors",parents);
        }
        state.putString("library-shelf-title",shelfTitle);
        state.putStringArrayList("library-selection",new ArrayList<>(selection));
        if(missingReading!=null)state.putString("missing-reading",missingReading.json().toString());
        if(editionSource!=null)state.putString("edition-source",editionSource.json().toString());
        state.putBoolean("picking-replacement",pickingReplacement);
        LibraryAnchor anchor=captureAnchor();
        if(anchor!=null)state.putBundle("library-anchor",anchor.save());
        if(libraryAnchor!=null)state.putBundle("library-parent-anchor",libraryAnchor.save());
        if(exclusions!=null){
            state.putString("exclusion-extensions",String.join(" ",exclusions.formats));
            state.putString("exclusion-folders",String.join("\n",exclusions.folders));
        }
        super.onSaveInstanceState(state);
    }

    private LibraryAnchor restoreLibraryView(Bundle state){
        if(state==null)return null;
        int selected=state.getInt("reading-filter");
        if(selected>=0&&selected<StatusFilter.values().length)statusFilter=StatusFilter.values()[selected];
        archiveScope=state.getBoolean("library-archive");
        libraryQuery=state.getString("library-parent-search","");
        libraryAnchor=LibraryAnchor.read(state.getBundle("library-parent-anchor"));
        if(!archiveScope){
            shelfKey=state.getString("library-shelf");
            if("progress".equals(shelfKey)){shelfKey=null;statusFilter=StatusFilter.READING;}
            shelfTitle=state.getString("library-shelf-title");
            if(SmartShelves.isSmart(shelfKey)){
                int parent=state.getInt("parent-filter");
                if(parent>=0&&parent<StatusFilter.values().length)parentStatus=StatusFilter.values()[parent];
                SmartShelves.Rule rule=smart.rules.get(shelfKey);
                if(rule!=null)shelfTitle=rule.name;
                else {shelfKey=null;shelfTitle=null;statusFilter=parentStatus;}
            }
            if(browsingFolders()){
                folderPath=state.getString("folder-path","");
                folderIndex=new LibraryFolders(this,bookFolders,scanDevice());
                Bundle parents=state.getBundle("folder-anchors");
                if(parents!=null)for(String path:parents.keySet())folderAnchors.put(path,LibraryAnchor.read(parents.getBundle(path)));
            }
        }
        updateScopeHeader();
        query.setText(state.getString("library-search",""));
        return LibraryAnchor.read(state.getBundle("library-anchor"));
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        setIntent(intent);
        if(BookShortcuts.isShortcut(intent)||ContinueWidget.requested(intent)){launchShortcut(intent);return;}
        Intent file=BookOpenActivity.bookIntent(intent);
        if(file!=null)accept(file);
    }
    private boolean canReadDocument(Book book){
        return BookTreeSources.canRead(BookTreeSources.readGrants(getContentResolver()),Uri.parse(book.location));
    }
    private TextView label(String text,int size,int color){
        TextView t=new TextView(this);t.setText(text);t.setTextSize(size);themedText(t,color,Typeface.NORMAL);return t;
    }
    private LinearLayout.LayoutParams insetLibraryRow(int height){
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,height);
        params.setMarginStart(dp(16));params.setMarginEnd(dp(16));
        return params;
    }
    GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    StateListDrawable buttonBackground(int normal,int pressed,int radius){
        StateListDrawable background=new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed},shape(pressed,radius));
        background.addState(new int[]{android.R.attr.state_focused},shape(pressed,radius));
        background.addState(new int[]{},shape(normal,radius));
        return background;
    }
    Button button(String text,boolean primary,View.OnClickListener listener){
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);
        b.setStateListAnimator(null);b.setBackgroundTintList(null);
        bindAppearance(b,a->{
            b.setTypeface(a.typeface,Typeface.BOLD);
            int foreground=primary?(a.dark?a.paper:Color.WHITE):a.accent;
            b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{a.muted,foreground}));
            int fill=primary?a.accent:a.control;
            b.setBackground(buttonBackground(fill,primary?ReadingAppearance.mix(fill,foreground,.14f):a.pressed,8));
        });
        b.setPadding(dp(12),0,dp(12),0);b.setOnClickListener(listener);return b;
    }
    private Button toolbarButton(String glyph,String description,Runnable action){
        Button control=button(glyph,false,v->action.run());
        control.setContentDescription(description);control.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,23);control.setMinWidth(0);
        control.setTooltipText(description);
        bindAppearance(control,a->{control.setBackground(buttonBackground(a.control,a.pressed,12));control.setPadding(0,0,0,0);});
        return control;
    }
    ImageButton iconButton(int icon,String description,Runnable action){
        ImageButton control=new ImageButton(this);
        control.setImageResource(icon);control.setScaleType(ImageView.ScaleType.CENTER);
        control.setPadding(0,0,0,0);control.setBackgroundTintList(null);control.setStateListAnimator(null);
        bindAppearance(control,a->{
            boolean plain=icon==R.drawable.library_more||icon==R.drawable.library_close;
            control.setBackground(buttonBackground(plain?Color.TRANSPARENT:a.control,a.pressed,12));
            control.setImageTintList(ColorStateList.valueOf(a.accent));
        });
        control.setContentDescription(description);control.setTooltipText(description);
        if(action!=null)control.setOnClickListener(view->action.run());
        return control;
    }
    private long installedVersionCode(){
        return Build.VERSION.SDK_INT>=28?installedApp.getLongVersionCode():installedApp.versionCode;
    }
    private boolean hasAppUpdate(){
        return websiteUpdates&&installedApp!=null&&
            AppUpdates.preferences(this).getLong(AppUpdates.LATEST_CODE,0)>installedVersionCode();
    }
    private void syncUpdateBadge(){
        boolean available=hasAppUpdate();
        updateBadge.setVisibility(available?View.VISIBLE:View.GONE);
        String label=getString(available?R.string.library_settings_update_available:R.string.library_settings);
        librarySettings.setContentDescription(label);
        librarySettings.setTooltipText(label);
    }
    private void hideKeyboard(){
        getSystemService(android.view.inputmethod.InputMethodManager.class)
            .hideSoftInputFromWindow(query.getWindowToken(),0);
    }
    private boolean selecting(){return !selection.isEmpty();}

    private boolean allShownSelected(){
        return !shown.isEmpty()&&shown.stream().allMatch(this::isRowSelected);
    }
    private void toggleAllShown(){
        if(deleting||shown.isEmpty())return;
        boolean add=!allShownSelected();
        for(Book book:shown)setBookSelected(book,add);
        updateSelectionBar();
        adapter.notifyDataSetChanged();
    }
    private void updateSelectionBar(){
        if(selecting()||filtered()||!inLibrary())dismissNotice.run();
        boolean active=selecting(),ready=!selection.isEmpty()&&!deleting;
        heading.setVisibility(active?View.GONE:View.VISIBLE);
        selectionBar.setVisibility(active?View.VISIBLE:View.GONE);
        selectionBack.setVisibility(shelfKey==null?View.GONE:View.VISIBLE);
        selectAll.setVisibility(active&&!shown.isEmpty()?View.VISIBLE:View.GONE);
        selectAll.setEnabled(!deleting);
        if(active)selectAll.setText(allShownSelected()?R.string.unselect_all:R.string.select_all);
        randomBook.setText(getResources().getConfiguration().fontScale>1.25f?R.string.random_short:R.string.random_book);
        randomBook.setVisibility(!active&&!inLibrary()&&!seriesShelf()&&!SmartShelves.isSmart(shelfKey)&&!searching&&!archiveScope&&statusFilter!=StatusFilter.FINISHED&&
            shown.size()>1?View.VISIBLE:View.GONE);
        boolean offerText=!active&&searching&&expansionQuery.length()>=3&&
            expansionQuery.length()<=BookTextSearch.MAX_QUERY&&!sourceBooks.isEmpty();
        insideBooks.setVisibility(offerText?View.VISIBLE:View.GONE);
        status.setGravity((!active&&inLibrary()&&!offerText?Gravity.START:Gravity.END)|Gravity.CENTER_VERTICAL);
        boolean offerDownload=!active&&seriesShelf()&&missingVolumes&&!searching&&!filtered();
        downloadSeriesButton.setVisibility(offerDownload?View.VISIBLE:View.GONE);
        shelfLabel.setVisibility(!active&&!offerText&&!offerDownload&&shelfKey!=null&&!browsingFolders()&&!LibraryShelves.special(shelfKey)?View.VISIBLE:View.GONE);
        int rows=selection.size();
        if(active&&!showCopies){
            Set<String> keys=new HashSet<>();
            for(String id:selection){
                Book file=sourceBooks.get(id);
                if(file!=null)keys.add(volumeKey(file));
            }
            rows=keys.size();
        }
        selectionTitle.setText(
            rows>0&&rows<selection.size()?getString(R.string.selection_copies,rows,selection.size()):
            getString(R.string.files_selected_count,selection.size()));
        shareSelectionButton.setEnabled(ready&&!sharing);
        selectionMenu.setEnabled(ready);
        shareSelectionButton.setAlpha(ready&&!sharing?1f:.38f);
        selectionMenu.setAlpha(ready?1f:.38f);
    }

    private void activateLibraryRow(LibraryRow row,boolean longPress){
        if(deleting||longPress&&scanProgress)return;
        if(!row.isCollection()&&row.book instanceof CloudLibrary.Remote){
            if(selecting())return;
            CloudLibrary.Remote item=(CloudLibrary.Remote)row.book;
            if(longPress)showRemoteActions(item);
            else if(item.downloadable)download(item);
            else dialog().setTitle(item.displayTitle()).setMessage(R.string.catalog_only_hint)
                .setPositiveButton(android.R.string.ok,null).show();
            return;
        }
        if(row.isCollection()){
            if(longPress||selecting()){
                boolean add=selectedMembers(row)<row.localCount();
                for(Book member:row.members)setBookSelected(member,add);
                updateSelectionBar();
                adapter.notifyDataSetChanged();
            }else if(libraryMode==LibraryMode.COVERS||SmartShelves.isSmart(row.special))openShelf(row);
            else setCollectionExpanded(row,!row.expanded);
        }
        else if(longPress||selecting())toggleSelection(row.book);
        else open(row.book);
    }
    private void refreshOpenedCopies(){
        if(!catalogReady)return;
        int request=++copyRequest;
        List<Book> files=new ArrayList<>(catalog),recent=new ArrayList<>(opened.values());
        worker.execute(()->{
            try{
                Set<String> missing=new HashSet<>();
                for(Book b:recent)if(BookIndex.missingLocalCopy(this,b))missing.add(b.identity);
                for(Book b:files)if(BookIndex.missingLocalCopy(this,b))missing.add(b.identity);
                if(!missing.isEmpty()){
                    recent.removeIf(b->missing.contains(b.identity));
                    files.removeIf(b->missing.contains(b.identity));
                }
                Map<String,String> paths=BookIndex.downloadPaths(this,recent);
                if(!paths.isEmpty()){
                    Set<String> indexed=new HashSet<>();
                    for(Book file:files)indexed.add(file.identity);
                    recent.removeIf(b->indexed.contains(paths.get(b.identity)));
                }
                Map<String,String> matches=BookIndex.openedCopies(this,files,recent);
                runOnUiThread(()->{
                    if(isDestroyed()||request!=copyRequest||
                        missing.isEmpty()&&matches.equals(openedCopies)&&paths.equals(downloadPaths))return;
                    if(!missing.isEmpty()){
                        if(opened.keySet().removeAll(missing))saveOpened();
                        catalog=new ArrayList<>(catalog);
                        catalog.removeIf(b->missing.contains(b.identity));
                        ContinueWidget.removed(this,missing);
                    }
                    LibraryAnchor anchor=captureAnchor();
                    downloadPaths=paths;
                    openedCopies=matches;
                    filter();
                    restoreAnchor(anchor,true);
                });
            }catch(java.io.InterruptedIOException cancelled){Thread.currentThread().interrupt();}
        });
    }

    private boolean visibleSource(Book book){
        return rules.visibleInLibrary(this,book);
    }

    private Map<String,List<String>> groupMemberships(){
        Map<String,List<String>> memberships=new HashMap<>();
        shelves.groups.forEach((name,members)->members.forEach(id->memberships.computeIfAbsent(id,k->new ArrayList<>()).add(name)));
        return memberships;
    }

    private Book libraryBook(Book source){
        Book b=bookEdits.apply(source);
        org.json.JSONObject label=catalogLabels.length()==0?null:catalogLabels.optJSONObject(CloudLibrary.stamp(b));
        if(label==null)return b;
        return new Book(b.name,b.location,label.optString("title",b.title),label.optString("author",b.author),
            b.modified,b.size,b.fingerprint,label.optString("series"),label.optDouble("volume",0),label.optString("seriesKey"),b.addedAt).withOpenedAt(b.openedAt);
    }

    private void addVersion(Map<String,List<Book>> rows,Book book){
        String key=showCopies?"file:"+book.identity:volumeKey(book);
        String edition=showCopies||catalogGroups.length()==0?"":catalogGroups.optString(CloudLibrary.stamp(book));
        boolean primary=edition.startsWith("*");
        if(!edition.isEmpty())key="edition:"+(primary?edition.substring(1):edition);
        List<Book> versions=rows.computeIfAbsent(key,k->new ArrayList<>());
        if(primary)versions.add(0,book);
        else versions.add(book);
    }

    private boolean inSearchScope(Book b,LibraryFolders.Level level){
        if(!visibleSource(b)||archiveScope!=shelves.archive.contains(b.identity))return false;
        if(level!=null){
            if(filtered()&&!statusFilter.accepts(readingStatus.isRead(b.identity)?100:readingStatus.progress(b.identity)))return false;
            if(!level.include(b,searching))return false;
        }else if(shelfKey!=null&&!SmartShelves.isSmart(shelfKey)){
            if(LibraryShelves.special(shelfKey)){
                if(!shelves.order(shelfKey).containsKey(b.identity))return false;
            }else if(seriesShelf()){
                if(b.series.isEmpty()||!shelfKey.equals("series:"+b.seriesKey()))return false;
            }else if(!shelves.groups.getOrDefault(shelfTitle,Collections.emptySet()).contains(b.identity))return false;
        }
        return true;
    }

    private void searchInsideBooks(){
        if(typing)filterFromInput();
        String phrase=BookTextSearch.phrase(query.getText().toString());
        if(textSearch!=null||phrase.length()<3||phrase.length()>BookTextSearch.MAX_QUERY)return;
        hideKeyboard();
        query.clearFocus();
        // Search the current scope even when the phrase doesn't occur in any title.
        LibraryFolders.Level level=browsingFolders()?folderIndex.new Level(folderPath,false):null;
        SmartShelves.Rule rule=smart.rules.get(shelfKey);
        Map<String,List<String>> groups=rule==null?Collections.emptyMap():groupMemberships();
        Map<String,List<Book>> rows=new LinkedHashMap<>();
        for(Book source:sourceBooks.values()){
            Book book=libraryBook(source);
            if(inSearchScope(book,level))addVersion(rows,book);
        }
        List<Book> books=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        long now=System.currentTimeMillis();
        for(List<Book> files:rows.values()){
            if(filtered()&&!statusFilter.accepts(readingProgress(files)))continue;
            if(rule!=null&&!smartMatch(rule,files,groups,now))continue;
            for(Book file:files)if(seen.add(volumeKey(file)))books.add(file);
        }
        textSearch=new TextSearchDialog(this,phrase,books,(book,hit)->{
            try{
                JSONObject target=new JSONObject().put("entry",hit.entry);
                if(hit.page>=0)target.put("position",new JSONObject().put("index",hit.page).put("offset",0));
                else target.put("search",phrase).put("section",hit.section);
                open(book,true,false,target.toString());
            }catch(JSONException invalid){Toast.makeText(this,R.string.no_matches,Toast.LENGTH_SHORT).show();}
        });
        textSearch.show(()->textSearch=null);
    }

    private void filter() {
        main.removeCallbacks(applySearch);
        typing=false;
        // Keep the visible order during the transition, even if an index scan finishes.
        if(openedOrderChanged)return;
        main.removeCallbacks(refreshStatus);
        collectionAnimation++;
        String q=CatalogRules.normalize(query.getText().toString());
        searching=!q.isEmpty();
        if(!expansionQuery.equals(q)){searchExpansion.clear();expansionQuery=q;}
        LibraryQuery lookup=new LibraryQuery(q);
        Map<Book,Integer> ranks=new java.util.IdentityHashMap<>();
        LinkedHashMap<String,Book> all=BookIndex.combined(catalog,opened.values(),downloadPaths);
        openedCopies.forEach((id,hash)->all.computeIfPresent(id,(key,book)->book.withFingerprint(hash)));
        sourceBooks.clear();sourceBooks.putAll(all);
        indexQueue();
        Map<String,List<String>> memberships=groupMemberships();
        Map<String,List<Book>> rows=new LinkedHashMap<>();
        LibraryFolders.Level level=browsingFolders()?folderIndex.new Level(folderPath,!filtered()&&!searching):null;
        for(Book source:all.values()) {
            Book b=libraryBook(source);
            if(!inSearchScope(b,level))continue;
            if(searching){
                String haystack=b.searchText(this);
                if(level!=null)haystack+=" "+CatalogRules.normalize(folderIndex.title(folderIndex.route(b)));
                if(inLibrary()&&memberships.containsKey(b.identity))
                    haystack+=" "+CatalogRules.normalize(String.join(" ",memberships.get(b.identity)));
                int rank=lookup.rank(haystack);
                if(rank==LibraryQuery.NONE)continue;
                ranks.put(b,rank==0&&hasExactTitle(b,q)?-1:rank);
            }
            addVersion(rows,b);
        }
        folders=level==null?Collections.emptyList():level.children();
        shown=new ArrayList<>();
        rowFiles.clear();

        SmartShelves.Rule activeSmart=smart.rules.get(shelfKey);
        smartFolders=null;
        long now=System.currentTimeMillis();
        for(List<Book> files:rows.values()){
            Book first=files.get(0);
            // The filter must agree with the progress displayed for the entire row of copies.
            StatusFilter active=statusFilter;
            if(active!=StatusFilter.ALL&&!active.accepts(readingProgress(files)))continue;
            if(activeSmart!=null&&!smartMatch(activeSmart,files,memberships,now))continue;
            shown.add(first);
            rowFiles.put(first.identity,files);
        }
        sortButton.setImageResource(sortDescending?R.drawable.library_sort:R.drawable.library_sort_ascending);
        sortButton.setContentDescription(getString(sortDescending?R.string.sort_descending:R.string.sort_ascending,sortName(sortOrder)));
        boolean canSort=!LibraryShelves.special(shelfKey)||!filtered()&&!searching&&shown.size()>1;
        sortButton.setEnabled(canSort);
        sortButton.setAlpha(canSort?1f:.38f);
        sortShown();
        // Render the local volumes in the same order used by the manual editor.
        if(seriesShelf()&&!customOrder(shelfKey))sortShelf(shelfKey,shown);
        if(LibraryShelves.special(shelfKey)||shelfKey!=null&&customOrder(shelfKey)){
            sortShelf(shelfKey,shown);
            sortButton.setContentDescription(getString(R.string.arrange_shelf));
        }
        if(!q.isEmpty()&&(shelfKey==null||!customOrder(shelfKey))){
            // Stable within a tier, including the user's existing sort.
            shown.sort(java.util.Comparator.comparingInt(ranks::get));
        }
        // Keep shown local-only for selection, sharing, random books and file operations.
        List<Book> displayed=new ArrayList<>(shown);
        if((inLibrary()||seriesShelf())&&!filtered()&&!cloudBooks.isEmpty()){
            for(CloudLibrary.Remote b:cloudBooks){
                if(seriesShelf()&&(b.series.isEmpty()||!shelfKey.equals("series:"+b.seriesKey())))continue;
                int rank=lookup.rank(b.searchText(this));
                if(rank==LibraryQuery.NONE)continue;
                if(searching)ranks.put(b,rank==0&&hasExactTitle(b,q)?-1:rank);
                rowFiles.put(b.identity,Collections.singletonList(b));
                displayed.add(b);
            }
        }
        int remoteCount=displayed.size()-shown.size();
        if(searching&&remoteCount>0&&inLibrary())displayed.sort(java.util.Comparator.comparingInt(ranks::get));
        missingVolumes=seriesShelf()&&remoteCount>0&&displayed.stream().anyMatch(
            b->b instanceof CloudLibrary.Remote&&((CloudLibrary.Remote)b).downloadable);
        buildLibraryRows(memberships,lookup,displayed);
        // Changing a query or opening a shelf should not discard earlier choices.
        if(catalogReady)selection.removeIf(id->{
            Book source=all.get(id);
            return source==null||archiveScope!=shelves.archive.contains(id)||!visibleSource(source);
        });
        updateSelectionBar();
        refreshLayout.setRefreshing(scanProgress);
        emptyActions.setVisibility(remoteCount==0&&q.isEmpty()&&!filtered()&&!scanning&&(inLibrary()&&all.isEmpty()||
            browsingFolders()&&folderPath.isEmpty()&&folders.isEmpty()&&shown.isEmpty())?View.VISIBLE:View.GONE);
        boolean firstRun=inLibrary()&&all.isEmpty()&&remoteCount==0&&q.isEmpty()&&!filtered()&&
            !selecting()&&!scanProgress&&!scanning&&error.isEmpty()&&smart.rules.isEmpty()&&!query.hasFocus();
        searchBar.setVisibility(firstRun?View.GONE:View.VISIBLE);
        summary.setVisibility(firstRun?View.GONE:View.VISIBLE);
        onlineSearch.setVisibility(inLibrary()&&!filtered()&&!scanning&&remoteCount==0&&shown.isEmpty()&&
            !q.isEmpty()?View.VISIBLE:View.GONE);
        boolean checkScan=indexed&&inLibrary()&&all.isEmpty()&&error.isEmpty()&&
            (scanDevice()||!bookFolders.folders().isEmpty());
        scanOptions.setVisibility(checkScan?View.VISIBLE:View.GONE);
        firstScan.setText(scanDevice()||checkScan?R.string.refresh_library:R.string.scan_find);
        librarySettings.setEnabled(!deleting&&!scanProgress);
        adapter.notifyDataSetChanged();
        String summaryText=deleting?getString(R.string.deleting_books):scanProgress?getString(R.string.refresh_running):!error.isEmpty()?error:
            all.isEmpty()&&remoteCount==0&&!indexed&&!archiveScope&&smart.rules.isEmpty()?"":q.isEmpty()?
            getString(seriesShelf()?R.string.volumes_count:R.string.books_count,shown.size()+remoteCount):getString(R.string.library_metadata_hits,shown.size()+remoteCount);
        boolean allowFilter=(activeSmart==null||activeSmart.status==StatusFilter.ALL)
            &&!scanProgress&&!deleting&&error.isEmpty()&&(!all.isEmpty()||filtered()||!smart.rules.isEmpty());
        if(!folders.isEmpty()&&!deleting&&!scanProgress&&error.isEmpty())
            summaryText=filtered()?getString(statusFilter.label):shown.isEmpty()?getString(R.string.folder_count,folders.size()):
                getString(R.string.folder_summary,folders.size(),shown.size());
        status.setEnabled(allowFilter);
        if(allowFilter&&!filtered()&&inLibrary()&&q.isEmpty()&&folders.isEmpty())
            summaryText=getString(R.string.filter_summary,getString(StatusFilter.ALL.label),shown.size()+remoteCount);
        if(allowFilter&&filtered()&&folders.isEmpty())summaryText=getString(R.string.filter_summary,getString(statusFilter.label),shown.size());
        regularSummary=summaryText;
        summaryFilter=allowFilter;
        if(scanProgress||deleting||!error.isEmpty()||!q.isEmpty()||filtered())refreshFeedback=null;
        paintSummary();
        empty.setText(scanProgress?"":!q.isEmpty()?getString(R.string.library_no_metadata):
            filtered()?getString(statusFilter==StatusFilter.FINISHED?R.string.empty_finished:
                statusFilter==StatusFilter.NEW?R.string.empty_unread:R.string.empty_reading):browsingFolders()?getString(R.string.folder_empty):archiveScope?getString(R.string.empty_archive):SmartShelves.isSmart(shelfKey)?getString(R.string.smart_empty):shelfKey!=null?getString(R.string.empty_shelf):
            !getPreferences(0).getBoolean("scan-device",true)&&bookFolders.folders().isEmpty()?getString(R.string.scan_disabled):
            indexed?(checkScan?scanEmptyHint():getString(R.string.no_books_found)):getString(R.string.library_empty_hint));
    }

    private String scanEmptyHint(){
        List<String> skipped=new ArrayList<>();
        if(!rules.allowsExtension("book.pdf"))skipped.add("PDF");
        if(!rules.allowsExtension("book.txt"))skipped.add("TXT");
        String hint=getString(R.string.scan_empty_hint);
        return skipped.isEmpty()?hint:hint+"\n"+getString(R.string.scan_empty_formats,String.join(", ",skipped));
    }
    private boolean hasExactTitle(Book book,String query){
        return CatalogRules.normalize(book.displayTitle()).equals(query);
    }
    private void buildLibraryRows(Map<String,List<String>> memberships,LibraryQuery query,List<Book> displayed){
        topLevelRows.clear();
        if(!inLibrary()){
            if(seriesShelf())sortShelf(shelfKey,displayed);
            for(Book book:displayed)topLevelRows.add(new LibraryRow(book));
            rebuildVisibleRows();
            return;
        }
        // A book has one selection identity, but may be rendered in multiple shelves.
        // Keep the order of the already sorted books in every collection.
        Map<String,LibraryRow> collections=new LinkedHashMap<>();
        List<LibraryRow> ordered=new ArrayList<>();
        Set<String> grouped=new HashSet<>();
        for(Book book:displayed){
            Set<String> groups=new LinkedHashSet<>();
            if(groupShelves)
                for(Book file:rowFiles.get(book.identity))groups.addAll(memberships.getOrDefault(file.identity,Collections.emptyList()));
            // Searching for a title returns the book once. A named shelf remains navigable.
            if(searching)groups.removeIf(name->query.rank(CatalogRules.normalize(name))==LibraryQuery.NONE);
            boolean series=groupSeries&&!book.series.isEmpty()&&
                (!searching||query.rank(CatalogRules.normalize(book.series))!=LibraryQuery.NONE);
            if(series)addCollection(collections,ordered,"series:"+book.seriesKey(),book,book.series,null,book.seriesKey());
            for(String name:groups){
                addCollection(collections,ordered,"group:"+name,book,name,name,null);
                grouped.add(book.identity);
            }
            if(groups.isEmpty()&&!series)ordered.add(new LibraryRow(book));
        }
        if(!searching){
            addSpecialShelf(LibraryShelves.FAVORITES,R.string.favorites);
            addSpecialShelf(LibraryShelves.QUEUE,R.string.reading_queue);
            long now=System.currentTimeMillis();
            for(SmartShelves.Rule rule:smart.rules.values()){
                if(!rule.pinned||filtered())continue;
                LibraryRow smartRow=new LibraryRow(null,rule.name,rule.name,null);
                smartRow.special=rule.key;
                topLevelRows.add(smartRow);
                for(Book book:shown){
                    if(!smartMatch(rule,rowFiles.get(book.identity),memberships,now))continue;
                    smartRow.members.add(book);
                }
            }
        }
        for(LibraryRow row:ordered){
            if(row.isCollection())sortShelf(row.key(),row.members);
            if(row.series!=null&&row.members.size()==1&&!searching){
                if(!grouped.contains(row.book.identity))topLevelRows.add(new LibraryRow(row.book));
            }else topLevelRows.add(row);
        }
        if(!searching&&!filtered()&&customOrder(null)){
            topLevelRows.sort(Comparator.comparingInt(row->libraryOrder.getOrDefault(row.rowKey(),Integer.MAX_VALUE)));
            sortButton.setContentDescription(getString(R.string.library_order));
        }
        rebuildVisibleRows();
    }

    // Top-level rows are distinct from shelf members. A single book can appear
    // inside several groups without giving those groups the same sort position.
    private final Map<String,Integer> libraryOrder=new HashMap<>();
    // Rank data survives changes of sort mode. Only the local view switches modes.
    private boolean customOrder(String key){
        if(key==null)return !libraryOrder.isEmpty()&&getPreferences(0).getBoolean("library-order-active",true);
        return !shelves.order(key).isEmpty()&&(LibraryShelves.special(key)||
            getPreferences(0).getBoolean("shelf-order-active:"+key,true));
    }
    private void chooseOrder(){
        if(customOrder(shelfKey)||(shelfKey==null?libraryOrder.isEmpty():shelves.order(shelfKey).isEmpty())){
            if(shelfKey==null)arrangeLibrary();else arrangeShelf();
            return;
        }
        getPreferences(0).edit().putBoolean(shelfKey==null?"library-order-active":"shelf-order-active:"+shelfKey,true).apply();
        filter();
        list.setSelection(0);
    }
    private void arrangeLibrary(){
        List<ShelfOrderDialog.Item> items=new ArrayList<>();
        for(LibraryRow row:topLevelRows){
            Book cover=row.book instanceof CloudLibrary.Remote?null:row.book;
            String detail=row.isCollection()?getString(R.string.books_count,row.members.size()):
                ShelfOrderDialog.byline(this,row.book);
            items.add(new ShelfOrderDialog.Item(row.rowKey(),row.title,detail,cover));
        }
        ShelfOrderDialog.edit(this,items,covers,rules,null,ordered->{
            JSONArray keys=new JSONArray();
            Set<String> visible=new HashSet<>();
            for(ShelfOrderDialog.Item item:ordered){keys.put(item.key);visible.add(item.key);}
            // Keep temporarily hidden rows so that toggling groups or archiving is reversible.
            libraryOrder.entrySet().stream().sorted(Map.Entry.comparingByValue())
                .forEach(entry->{if(!visible.contains(entry.getKey()))keys.put(entry.getKey());});
            getPreferences(0).edit().putString("library-order",keys.toString()).putBoolean("library-order-active",true).apply();
            loadLibraryOrder();
            filter();list.setSelection(0);
        });
    }
    private void loadLibraryOrder(){
        libraryOrder.clear();
        try{
            JSONArray keys=new JSONArray(getPreferences(0).getString("library-order","[]"));
            for(int i=0;i<keys.length();i++)libraryOrder.put(keys.getString(i),i);
        }catch(JSONException invalid){libraryOrder.clear();}
    }
    private int shelfRank(Book book,Map<String,Integer> ranks){
        int rank=Integer.MAX_VALUE;
        for(Book file:rowFiles.get(book.identity))rank=Math.min(rank,ranks.getOrDefault(file.identity,Integer.MAX_VALUE));
        return rank;
    }
    private void sortShelf(String key,List<Book> books){
        Map<String,Integer> ranks=customOrder(key)?shelves.order(key):Collections.emptyMap();
        if(key.startsWith("series:")&&(sortOrder==0||!ranks.isEmpty()))
            books.sort(Comparator.comparingDouble(b->b.volume>0?b.volume:Double.MAX_VALUE));
        if(!ranks.isEmpty())books.sort(Comparator.comparingInt(book->shelfRank(book,ranks)));
    }
    private void addSpecialShelf(String key,int label){
        Map<String,Integer> ranks=shelves.order(key);
        if(ranks.isEmpty())return;
        List<Book> members=new ArrayList<>();
        for(Book book:shown)if(shelfRank(book,ranks)!=Integer.MAX_VALUE)members.add(book);
        if(members.isEmpty())return;
        sortShelf(key,members);
        String title=getString(label);
        LibraryRow row=new LibraryRow(members.get(0),title,title,null);
        row.special=key;
        row.members.addAll(members);
        topLevelRows.add(row);
    }
    private void rebuildVisibleRows(){
        libraryRows.clear();
        SharedPreferences preferences=getPreferences(MODE_PRIVATE);
        for(LibraryRow row:topLevelRows){
            libraryRows.add(row);
            if(libraryMode==LibraryMode.COVERS||!row.isCollection()||SmartShelves.isSmart(row.special))continue;
            row.expanded=searching?searchExpansion.getOrDefault(row.expansionKey(),true):
                preferences.getBoolean(row.expansionKey(),false);
            if(row.expanded)for(Book book:row.members)libraryRows.add(new LibraryRow(book,row.expansionKey()));
        }
    }
    private void setCollectionExpanded(LibraryRow row,boolean expanded){
        boolean animate=row.expanded!=expanded&&ValueAnimator.areAnimatorsEnabled();
        Map<String,Integer> previousTops=animate?new HashMap<>():Collections.emptyMap();
        float previousAngle=row.expanded?90f:0f;
        if(animate)for(int i=0;i<list.getChildCount();i++){
            View line=list.getChildAt(i);
            BookRow child=bookRowIn(line);
            if(child==null||child.boundRow==null)continue;
            previousTops.put(child.boundRow.rowKey(),line.getTop()+Math.round(child.getTranslationY()));
            if(child.boundRow==row)previousAngle=child.chevron.getRotation();
        }
        LibraryAnchor anchor=captureAnchor();
        if(!expanded&&anchor!=null&&anchor.key.startsWith(row.expansionKey()+"\n"))
            anchor=new LibraryAnchor(row.rowKey(),anchor.index,0);
        if(searching)searchExpansion.put(row.expansionKey(),expanded);
        else getPreferences(MODE_PRIVATE).edit().putBoolean(row.expansionKey(),expanded).apply();
        rebuildVisibleRows();
        adapter.notifyDataSetChanged();
        restoreAnchor(anchor,true);
        if(animate)animateCollectionRows(row.expansionKey(),expanded,previousAngle,previousTops);
    }
    private BookRow bookRowIn(View line){
        return line instanceof BookRow?(BookRow)line:null;
    }
    private void animateCollectionRows(String key,boolean expanded,float previousAngle,Map<String,Integer> previousTops){
        int animation=++collectionAnimation;
        list.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            @Override public boolean onPreDraw(){
                list.getViewTreeObserver().removeOnPreDrawListener(this);
                if(animation!=collectionAnimation)return true;
                for(int i=0;i<list.getChildCount();i++){
                    View line=list.getChildAt(i);
                    BookRow child=bookRowIn(line);
                    if(child==null||child.boundRow==null)continue;
                    LibraryRow row=child.boundRow;
                    Integer oldTop=previousTops.get(row.rowKey());
                    if(oldTop!=null&&oldTop!=line.getTop())child.animateEntry(oldTop-line.getTop(),1f);
                    else if(oldTop==null&&expanded&&key.equals(row.parentKey))child.animateEntry(-dp(12),0f);
                    if(row.isCollection()&&key.equals(row.expansionKey()))child.animateChevron(previousAngle,expanded);
                }
                return true;
            }
        });
    }
    private void addCollection(Map<String,LibraryRow> collections,List<LibraryRow> ordered,
                               String key,Book book,String title,String group,String series){
        LibraryRow row=collections.get(key);
        if(row==null){
            row=new LibraryRow(book,title,group,series);
            collections.put(key,row);ordered.add(row);
        }
        row.members.add(book);
    }
    private void sortShown() {
        Collator alphabet=Collator.getInstance();
        alphabet.setStrength(Collator.SECONDARY);
        Comparator<Book> title=Comparator.comparing(Book::displayTitle,alphabet).thenComparing(b->b.location);
        int order=sortOrder;
        Map<String,Integer> recentRanks=new HashMap<>();
        if(order==0){
            int rank=opened.size();
            for(String identity:opened.keySet())recentRanks.put(identity,rank--);
        }
        Comparator<Book> key;
        switch(order){
            case 0:key=Comparator.comparingLong(this::recentActivity).thenComparingInt(b->recentRank(b,recentRanks));break;
            case 2:key=Comparator.comparing(b->b.author,alphabet);break;
            case 3:key=Comparator.comparingLong(b->b.modified);break;
            case 4:key=Comparator.comparingLong(this::firstAdded);break;
            default:key=Comparator.comparing(Book::displayTitle,alphabet);
        }
        shown.sort(Comparator.comparing((Book b)->order==0?recentActivity(b)<=0:missingSortValue(b,order))
            .thenComparing(sortDescending?key.reversed():key).thenComparing(title));
    }
    private boolean missingSortValue(Book book,int order){
        switch(order){
            case 2:return book.author.isEmpty();
            case 3:return book.modified<=0;
            case 4:return firstAdded(book)<=0;
            default:return false;
        }
    }
    private int recentRank(Book book,Map<String,Integer> ranks){
        int rank=0;
        for(Book copy:rowFiles.get(book.identity))rank=Math.max(rank,ranks.getOrDefault(copy.identity,0));
        return rank;
    }
    private long firstAdded(Book book){return firstAdded(rowFiles.get(book.identity));}
    private static long firstAdded(List<Book> files){
        long first=-1;
        for(Book copy:files){
            if(copy.addedAt>0&&(first<0||copy.addedAt<first))first=copy.addedAt;
        }
        return first;
    }

    private long recentActivity(Book book){
        long recent=-1;
        for(Book copy:rowFiles.get(book.identity)){
            Book source=sourceBooks.get(copy.identity);
            recent=Math.max(recent,Math.max(copy.recentDate(),source==null?-1:source.openedAt));
        }
        return recent;
    }
    private void toggleSelection(Book book){
        setBookSelected(book,!isRowSelected(book));
        updateSelectionBar();
        adapter.notifyDataSetChanged();
    }
    private void setBookSelected(Book book,boolean selected){
        if(book instanceof CloudLibrary.Remote)return;
        for(Book file:rowFiles.get(book.identity)){
            if(selected)selection.add(file.identity);else selection.remove(file.identity);
        }
    }
    private void clearSelection(){
        if(deleting)return;
        selection.clear();
        updateSelectionBar();
        adapter.notifyDataSetChanged();
    }
    private boolean isRowSelected(Book book){
        return rowFiles.get(book.identity).stream().allMatch(file->selection.contains(file.identity));
    }
    private boolean hasUnfinishedRow(Book book){
        return rowFiles.get(book.identity).stream().noneMatch(copy->readingStatus.isRead(copy.identity));
    }
    private void showSelectionActions(){
        if(selection.isEmpty()||deleting)return;
        BookActions menu=new BookActions(selectionTitle.getText().toString(),true);
        Set<String> ids=new LinkedHashSet<>(selection);
        if(ids.stream().anyMatch(id->!readingStatus.isRead(id)))
            menu.add(R.drawable.library_checked,getString(R.string.mark_books_finished),()->markFinished(ids,true));
        menu.organize(ids,this::chooseGroup);
        menu.archive(this::archiveSelection);
        menu.group(R.string.book_files_tools);
        menu.add(R.drawable.library_pencil,getString(R.string.edit),this::chooseBookToEdit);
        menu.add(R.drawable.library_zip,getString(R.string.transfer_create),()->openTransfer(new ArrayList<>(ids)));
        settingsDivider(menu.rows);
        menu.add(R.drawable.library_trash,getString(R.string.delete_files_action),this::confirmDelete).setEnabled(!scanning);
        menu.show();
    }
    /** Both groups stay mounted so switching tabs never closes or reopens a window. */
    private final class BookActions{
        final LinearLayout body=new LinearLayout(LibraryActivity.this);
        final LinearLayout tabs=new LinearLayout(LibraryActivity.this);
        final FrameLayout pages=new FrameLayout(LibraryActivity.this);
        final AlertDialog sheet;
        LinearLayout rows;
        BookActions(Book book){this(volumeLabel(book,seriesShelf())+book.displayTitle(),true);}
        BookActions(String heading,boolean grouped){
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(12),dp(8),dp(12),dp(12));
            LinearLayout header=new LinearLayout(LibraryActivity.this);
            header.setGravity(Gravity.CENTER_VERTICAL);
            TextView title=label(heading,17,INK);
            themedText(title,INK,Typeface.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPaddingRelative(dp(12),0,0,0);
            header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
            sheet=dialog().setView(body).create();
            header.addView(iconButton(R.drawable.library_close,getString(R.string.close),sheet::dismiss),dp(48),dp(48));
            body.addView(header);
            tabs.setBaselineAligned(false);
            LinearLayout.LayoutParams tabBox=new LinearLayout.LayoutParams(-1,-2);
            tabBox.topMargin=dp(4);
            tabBox.bottomMargin=dp(4);
            body.addView(tabs,tabBox);
            body.addView(pages,new LinearLayout.LayoutParams(-1,-2,1));
            group(R.string.book_organize);
            if(!grouped)tabs.setVisibility(View.GONE);
        }
        void group(int label){
            int index=pages.getChildCount();
            Button tab=button(getString(label),false,v->select(index));
            tab.setMinHeight(dp(48));
            tab.setTextSize(15);
            bindAppearance(tab,a->{
                tab.setBackground(buttonBackground(tab.isSelected()?a.control:Color.TRANSPARENT,a.pressed,10));
                tab.setTextColor(tab.isSelected()?a.accent:a.muted);
            });
            tabs.addView(tab,new LinearLayout.LayoutParams(0,-1,1));
            rows=new LinearLayout(LibraryActivity.this);
            rows.setOrientation(LinearLayout.VERTICAL);
            ScrollView scroll=new ScrollView(LibraryActivity.this);
            scroll.setScrollbarFadingEnabled(false);
            scroll.addView(rows,-1,-2);
            pages.addView(scroll,new FrameLayout.LayoutParams(-1,-2));
        }
        void select(int selected){
            for(int i=0;i<pages.getChildCount();i++){
                boolean active=i==selected;
                pages.getChildAt(i).setVisibility(active?View.VISIBLE:View.INVISIBLE);
                Button tab=(Button)tabs.getChildAt(i);
                tab.setSelected(active);
                repaint(tab);
            }
        }
        Button add(String title,Runnable action){
            Button row=settingsLink(rows,R.string.book_actions,()->{sheet.dismiss();action.run();});
            row.setText(title);
            return row;
        }
        Button add(int icon,String title,Runnable action){
            Button row=add(title,action);
            android.graphics.drawable.Drawable glyph=getDrawable(icon).mutate();
            glyph.setBounds(0,0,dp(22),dp(22));
            row.setCompoundDrawablesRelative(glyph,null,null,null);
            row.setCompoundDrawablePadding(dp(14));
            bindAppearance(row,a->{
                boolean destructive=icon==R.drawable.library_trash;
                ColorStateList colors=new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                    new int[]{a.muted,destructive?a.danger:a.accent});
                glyph.setTintList(colors);
                if(destructive)row.setTextColor(colors);
            });
            return row;
        }
        void organize(Set<String> ids,Runnable group){
            if(!archiveScope){
                shelfAction((label,run)->add(label==R.string.favorite_add?R.drawable.library_favorite:R.drawable.library_star,
                    getString(label),run),ids,LibraryShelves.FAVORITES,R.string.favorite_add,R.string.favorite_remove);
                shelfAction((label,run)->add(label==R.string.queue_add?R.drawable.library_queue_add:R.drawable.library_queue_remove,
                    getString(label),run),ids,LibraryShelves.QUEUE,R.string.queue_add,R.string.queue_remove);
            }
            add(R.drawable.library_add_books,getString(R.string.add_to_group),group);
        }
        void archive(Runnable action){
            add(archiveScope?R.drawable.library_unarchive:R.drawable.library_archive_box,
                getString(archiveScope?R.string.restore_from_archive:R.string.archive_action),action);
        }
        void choice(String title,boolean active,Runnable action){
            Button row=add(title,action);
            row.setSelected(active);
            if(active){
                android.graphics.drawable.Drawable check=getDrawable(R.drawable.library_checked).mutate();
                check.setTint(appearance.accent);
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,check,null);
                row.setCompoundDrawablePadding(dp(8));
                bindAppearance(row,a->row.setTextColor(a.accent));
            }
        }
        void show(){
            select(0);
            showBottomDialog(sheet);
        }
    }

    private void showBookActions(Book book){
        BookActions menu=new BookActions(book);
        List<Book> copies=new ArrayList<>(rowFiles.get(book.identity));
        Set<String> identities=new LinkedHashSet<>();
        for(Book copy:copies)identities.add(copy.identity);
        if(hasUnfinishedRow(book))menu.add(R.drawable.library_checked,getString(R.string.mark_finished),()->markFinished(identities,false));
        menu.organize(identities,()->chooseGroup(identities));
        menu.add(R.drawable.library_calendar,getString(R.string.reading_dates),()->ReadingDatesDialog.show(this,readingStatus.dates(book.identity)));
        menu.archive(()->archiveBooks(identities));
        menu.group(R.string.book_files_tools);
        if(copies.size()>1)menu.add(R.drawable.selection_copy,getString(R.string.book_files_count,copies.size()),()->showBookCopies(book));
        menu.add(R.drawable.library_share,getString(R.string.share_file),()->{
            if(copies.size()==1){BookShare.openChooser(this,sourceBooks.getOrDefault(book.identity,book));return;}
            String[] paths=new String[copies.size()];
            for(int i=0;i<paths.length;i++)paths[i]=displayPath(copies.get(i));
            dialog().setTitle(R.string.share_file).setItems(paths,(d,i)->BookShare.openChooser(this,copies.get(i)))
                .setNegativeButton(R.string.cancel,null).show();
        });
        menu.add(R.drawable.library_pencil,identities.size()>1?getString(R.string.edit_file_count,identities.size()):getString(R.string.edit),()->editBook(book,copies));
        if(!archiveScope&&showCopies&&!book.fingerprint.isEmpty()&&EditionSession.mergeable(book)){
            List<Book> duplicates=new ArrayList<>();
            for(Book candidate:sourceBooks.values())if(book.fingerprint.equals(candidate.fingerprint)&&
                !shelves.archive.contains(candidate.identity)&&visibleSource(candidate))duplicates.add(bookEdits.apply(candidate));
            if(duplicates.size()>1)menu.add(R.drawable.library_merge,getString(R.string.edition_merge),()->choosePrimary(duplicates));
        }
        menu.add(R.drawable.library_home,getString(R.string.pin_book),()->pinBook(book));
        settingsDivider(menu.rows);
        List<Book> localFiles=catalogGroups.has(CloudLibrary.stamp(book))?Collections.singletonList(book):copies;
        SharedPreferences cloudPrefs=CloudSync.prefs(this);
        String digest=CloudStorage.syncedDigest(cloudPrefs,localFiles,catalogLabels);
        Runnable erase=()->confirmDelete(localFiles,localFiles.size()>1);
        int deletion=!digest.isEmpty()?R.string.delete_options:
            localFiles.size()>1?R.string.delete_all_copies:R.string.delete_from_device;
        menu.add(R.drawable.library_trash,getString(deletion),()->{
            if(digest.isEmpty())erase.run();
            else if(digest.equals(CloudStorage.syncedDigest(CloudSync.prefs(this),localFiles,catalogLabels)))
                CloudStorage.menu(this,digest,book.displayTitle(),erase,this::syncCatalog);
            else refreshCloud();
        }).setEnabled(!scanning);
        menu.show();
    }
    private void shelfActions(PopupMenu menu,Set<String> ids){
        if(archiveScope)return;
        shelfAction((label,action)->menuAction(menu,getString(label),action),ids,LibraryShelves.FAVORITES,R.string.favorite_add,R.string.favorite_remove);
        shelfAction((label,action)->menuAction(menu,getString(label),action),ids,LibraryShelves.QUEUE,R.string.queue_add,R.string.queue_remove);
    }
    private void shelfAction(java.util.function.BiConsumer<Integer,Runnable> add,Set<String> ids,String key,int addLabel,int removeLabel){
        Set<String> members=shelves.order(key).keySet();
        boolean allIncluded=members.containsAll(ids);
        if(!showCopies&&!allIncluded){
            // A newly discovered duplicate should not turn a remove action into add.
            Set<String> volumes=new HashSet<>(),included=new HashSet<>();
            for(String id:ids){
                Book file=sourceBooks.get(id);
                String volume=file==null?"file:"+id:volumeKey(file);
                volumes.add(volume);
                if(members.contains(id))included.add(volume);
            }
            allIncluded=included.containsAll(volumes);
        }
        boolean removing=allIncluded;
        add.accept(removing?removeLabel:addLabel,()->{
            LibraryAnchor anchor=captureAnchor();
            shelves.toggle(key,ids,removing);
            selection.clear();filter();
            restoreAnchor(anchor,true);
            showShelfChange(key,removing);
        });
    }
    private void showShelfChange(String key,boolean removing){
        boolean queue=LibraryShelves.QUEUE.equals(key);
        int notice=removing?(queue?R.string.queue_removed:R.string.favorite_removed):
            (queue?R.string.queue_added:R.string.favorite_added);
        shelfNotice.removeCallbacks(dismissNotice);
        if(removing||!inLibrary()||filtered()){
            dismissNotice.run();
            Toast.makeText(this,notice,Toast.LENGTH_SHORT).show();
            return;
        }
        shelfNotice.setText(getString(R.string.shelf_notice,getString(notice)));
        shelfNotice.setOnClickListener(v->{
            dismissNotice.run();
            if(!inLibrary()||selecting()||deleting||filtered()||shelves.order(key).isEmpty())return;
            shelfKey=key;
            shelfTitle=getString(queue?R.string.reading_queue:R.string.favorites);
            enterScope();
            animateShelf(1);
        });
        shelfNotice.setVisibility(View.VISIBLE);
        int duration=4000;
        if(Build.VERSION.SDK_INT>=29){
            android.view.accessibility.AccessibilityManager manager=getSystemService(android.view.accessibility.AccessibilityManager.class);
            if(manager!=null)duration=manager.getRecommendedTimeoutMillis(duration,
                android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT|
                android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS);
        }
        shelfNotice.postDelayed(dismissNotice,duration);
    }
    private String queueKey(Book book){return showCopies?"file:"+book.identity:volumeKey(book);}
    private List<Book> orderedQueue(){
        Map<String,Integer> order=shelves.order(LibraryShelves.QUEUE);
        List<Book> books=new ArrayList<>();
        for(String id:order.keySet()){
            Book source=sourceBooks.get(id);
            if(source==null||shelves.archive.contains(id))continue;
            Book book=bookEdits.apply(source);
            if(visibleSource(book))books.add(book);
        }
        books.sort(Comparator.comparingInt((Book b)->order.get(b.identity)).thenComparing(b->b.identity));
        return books;
    }
    private void indexQueue(){
        queueNumbers.clear();
        for(Book book:orderedQueue())queueNumbers.putIfAbsent(queueKey(book),queueNumbers.size()+1);
    }
    private Integer queueRank(Book book){
        return archiveScope?null:queueNumbers.get(queueKey(book));
    }
    private Book nextQueued(Book current,List<Book> volumes){
        if(shelves.order(LibraryShelves.QUEUE).isEmpty())return null;
        Set<String> skip=new HashSet<>();
        Book source=sourceBooks.getOrDefault(current.identity,current);
        skip.add(volumeKey(source));
        for(Book book:sourceBooks.values())if(readingStatus.isRead(book.identity))skip.add(volumeKey(book));
        for(Book book:orderedQueue()){
            if(skip.contains(volumeKey(book))||book.identity.equals(current.identity))continue;
            if(!book.isDocument()&&!new File(book.location).isFile())continue;
            // Do not offer the same book twice or jump past the head of the queue.
            for(Book volume:volumes)if(volumeKey(volume).equals(volumeKey(book)))return null;
            return book;
        }
        return null;
    }
    private void suggestBook(){
        hideKeyboard();
        Set<String> finished=new HashSet<>();
        for(Book source:sourceBooks.values())if(readingStatus.isRead(source.identity))finished.add(volumeKey(source));
        Map<String,Book> pool=new LinkedHashMap<>();
        for(Book book:shown){
            String key=volumeKey(book);
            if(!shelves.archive.contains(book.identity)&&!finished.contains(key))pool.putIfAbsent(key,book);
        }
        if(pool.isEmpty()){
            Toast.makeText(this,R.string.no_unread,Toast.LENGTH_SHORT).show();
            return;
        }
        List<Book> choices=new ArrayList<>(pool.values());
        Collections.shuffle(choices);
        showSuggestion(choices,0);
    }
    private void showSuggestion(List<Book> choices,int index){
        Book book=choices.get(index);
        AlertDialog.Builder suggestion=dialog().setTitle(R.string.random_unread)
            .setView(suggestionView(book))
            .setPositiveButton(R.string.read_suggestion,(d,w)->open(book))
            .setNegativeButton(R.string.cancel,null);
        if(choices.size()>1)suggestion.setNeutralButton(R.string.another_book,
            (d,w)->showSuggestion(choices,(index+1)%choices.size()));
        suggestion.show();
    }
    private View suggestionView(Book book){
        boolean grid=libraryMode==LibraryMode.COVERS,compact=libraryMode==LibraryMode.COMPACT;
        LinearLayout row=new LinearLayout(this);
        row.setOrientation(grid?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(22),dp(16),dp(22),dp(8));
        FrameLayout jacket=new FrameLayout(this);
        jacket.setBackground(shape(appearance.control,6));
        jacket.setClipToOutline(true);
        jacket.addView(new LibraryCoverTile.MiniCover(this),-1,-1);
        ImageView image=new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(appearance.control);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        jacket.addView(image,-1,-1);
        covers.bind(image,book,rules);
        int height=grid?Math.min(dp(232),getResources().getDisplayMetrics().heightPixels/3):dp(compact?58:104);
        row.addView(jacket,new LinearLayout.LayoutParams(Math.round(height*.7f),height));
        LinearLayout info=new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(grid?0:dp(14),grid?dp(12):0,0,0);
        row.addView(info,grid?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1));
        TextView title=label(book.displayTitle(),compact?15:18,INK);
        themedText(title,INK,Typeface.BOLD);
        title.setGravity(grid?Gravity.CENTER:Gravity.START);
        info.addView(title,-1,-2);
        if(!book.author.isEmpty()){
            TextView author=label(book.author,14,MUTED);
            author.setGravity(grid?Gravity.CENTER:Gravity.START);
            info.addView(author,-1,-2);
        }
        if(!compact&&!grid)info.addView(label(book.type(),12,MUTED),-1,-2);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(row);
        return scroll;
    }
    private void pinBook(Book book){
        Book source=sourceBooks.getOrDefault(book.identity,book);
        CatalogRules activeRules=rules;
        worker.execute(()->{
            BookShortcuts.Pin pin=BookShortcuts.prepare(this,source,book,activeRules);
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                if(pin==null)Toast.makeText(this,R.string.book_file_unavailable,Toast.LENGTH_LONG).show();
                else pin.request(this);
            });
        });
    }
    private void continueReading(){
        Book previous=ContinueWidget.last(this);
        if(previous==null){if(!inLibrary())leaveScope();return;}
        Book current=sourceBooks.get(previous.identity);
        if(current!=null&&current.modified==previous.modified&&current.size==previous.size){
            resumeBook(current,BookTreeSources.readGrants(getContentResolver()));
            return;
        }
        // A scan can remove the original path before the widget is tapped.
        // Match the exact content using the same recovery route as pinned books.
        int request=++openRequest;
        shortcutOpening=true;
        openingBook.setVisibility(View.VISIBLE);
        ReadingBackup.readBinding(getApplicationContext(),previous.readerId(),raw->{
            if(isDestroyed()||isFinishing()||request!=openRequest)return;
            String digest=null;
            try{
                JSONObject binding=new JSONObject(raw==null?"{}":raw);
                if(binding.optString("entry").isEmpty())digest=binding.optString("digest");
            }catch(JSONException ignored){}
            if(digest!=null&&digest.matches("[0-9a-f]{64}")){
                checkShortcut(digest,previous,new ArrayList<>(sourceBooks.values()),false);
            }else{
                shortcutOpening=false;
                resumeBook(previous,BookTreeSources.readGrants(getContentResolver()));
            }
        });
    }
    private boolean shortcutOpening;
    private void launchShortcut(Intent intent){
        if(!catalogReady){pendingShortcut=intent;return;}
        if(ContinueWidget.requested(intent)){
            continueReading();
            return;
        }
        String id=intent.getStringExtra(BookShortcuts.EXTRA);
        Book previous=BookShortcuts.lookup(this,id);
        if(previous==null){
            Toast.makeText(this,R.string.book_file_unavailable,Toast.LENGTH_SHORT).show();
            return;
        }
        checkShortcut(id,previous,new ArrayList<>(sourceBooks.values()),false);
    }
    private void checkShortcut(String id,Book previous,List<Book> candidates,boolean picked){
        int request=++openRequest;
        shortcutOpening=true;
        openingBook.setVisibility(View.VISIBLE);
        worker.execute(()->{
            Book found=BookShortcuts.resolve(this,id,previous,candidates,picked);
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||request!=openRequest)return;
                shortcutOpening=false;
                if(found==null){
                    hideOpeningBook();
                    missingReading=previous;missingShortcut=id;
                    if(picked)Toast.makeText(this,R.string.shortcut_wrong_file,Toast.LENGTH_LONG).show();
                    offerReadingRecovery();
                    return;
                }
                missingShortcut=null;missingReading=null;
                if(previous.location.equals(found.location)){open(found,true);return;}
                // A book may have been pinned before it was ever opened.
                ReadingBackup.readBinding(getApplicationContext(),previous.readerId(),result->{
                    if(isDestroyed()||isFinishing()||request!=openRequest)return;
                    JSONObject binding=null;
                    try{if(result!=null)binding=new JSONObject(result);}catch(JSONException ignored){}
                    if(binding==null||binding.optString("digest").isEmpty()){
                        shelves.relink(previous.identity,found.identity);
                        BookShortcuts.remember(this,id,found);
                        open(found,true);
                        return;
                    }
                    missingReading=previous;missingShortcut=id;
                    checkReplacement(previous,found,true,request);
                });
            });
        });
    }
    private void pickCover(){
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),PICK_COVER);
        }catch(ActivityNotFoundException unavailable){
            Toast.makeText(this,R.string.file_picker_unavailable,Toast.LENGTH_SHORT).show();
        }
    }
    private void saveCover(List<String> ids,Bitmap image){
        worker.execute(()->{
            try{
                BookCovers.setCustom(this,ids,image);
            }catch(java.io.IOException|RuntimeException failure){
                runOnUiThread(()->Toast.makeText(this,R.string.cover_failed,Toast.LENGTH_SHORT).show());
                return;
            }
            runOnUiThread(()->{
                if(isDestroyed())return;
                covers.close();
                covers=new CoverLoader(this);
                adapter.notifyDataSetChanged();
            });
        });
    }
    private MenuItem menuAction(PopupMenu menu,String title,Runnable action){
        return menu.getMenu().add(menuLabel(title)).setOnMenuItemClickListener(item->{action.run();return true;});
    }
    private List<Book> selectedFiles(){
        List<Book> files=new ArrayList<>();
        for(String id:selection){
            Book book=sourceBooks.get(id);
            if(book!=null)files.add(bookEdits.apply(book));
        }
        return files;
    }
    private Map<String,List<Book>> selectedRows(){
        Map<String,List<Book>> rows=new LinkedHashMap<>();
        for(Book file:selectedFiles()){
            String key=showCopies?"file:"+file.identity:volumeKey(file);
            rows.computeIfAbsent(key,unused->new ArrayList<>()).add(file);
        }
        return rows;
    }
    private void shareSelection(){
        if(selection.isEmpty()||sharing||deleting)return;
        List<Book> files=selectedFiles();
        if(files.isEmpty())return;
        if(files.size()==1){prepareShare(files,false);return;}
        int books=distinctBooks(files);
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(22),dp(8),dp(22),0);
        content.addView(label(getString(R.string.book_file_counts,books,files.size()),14,GREEN));
        ListView preview=new ListView(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int limit=getResources().getDisplayMetrics().heightPixels/3;
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };
        preview.setDivider(null);
        preview.setAdapter(new BaseAdapter(){
            public int getCount(){return files.size();}
            public Book getItem(int i){return files.get(i);}
            public long getItemId(int i){return i;}
            public boolean areAllItemsEnabled(){return false;}
            public boolean isEnabled(int i){return false;}
            public View getView(int i,View recycled,ViewGroup parent){
                LinearLayout row=(LinearLayout)recycled;
                if(row==null){
                    row=new LinearLayout(LibraryActivity.this);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(0,dp(6),0,dp(6));
                    row.addView(label("",15,INK));
                    TextView path=label("",12,MUTED);
                    path.setMaxLines(2);
                    path.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(path);
                }
                ((TextView)row.getChildAt(0)).setText(getItem(i).displayTitle());
                ((TextView)row.getChildAt(1)).setText(displayPath(getItem(i)));
                return row;
            }
        });
        content.addView(preview,new LinearLayout.LayoutParams(-1,-2));
        AlertDialog choices=dialog().setTitle(R.string.text_selection_share).setView(content)
            .setNegativeButton(R.string.cancel,null).create();
        for(boolean zip:new boolean[]{false,true}){
            LinearLayout.LayoutParams row=new LinearLayout.LayoutParams(-1,-2);
            row.topMargin=dp(8);
            Button action=button(getString(zip?R.string.share_as_zip:R.string.share_separate_files),false,v->{
                choices.dismiss();
                prepareShare(files,zip);
            });
            content.addView(action,row);
        }
        choices.show();
    }
    private void prepareShare(List<Book> files,boolean archive){
        sharing=true;
        updateSelectionBar();
        if(archive)Toast.makeText(this,R.string.preparing_share_archive,Toast.LENGTH_SHORT).show();
        shareWorker.execute(()->{
            try{
                BookShare.Transfer transfer=BookShare.prepare(getApplicationContext(),files,archive);
                runOnUiThread(()->{
                    sharing=false;
                    if(isDestroyed()||isFinishing()||!resumed){transfer.discard(this);return;}
                    updateSelectionBar();
                    transfer.choose(this);
                });
            }catch(java.io.IOException|SecurityException failure){
                runOnUiThread(()->{
                    sharing=false;
                    if(isDestroyed()||isFinishing())return;
                    updateSelectionBar();
                    Toast.makeText(this,BookShare.failureMessage(failure),Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    private void markFinished(Set<String> books,boolean fromSelection){
        if(books.isEmpty())return;
        readingStatus.markFinished(books);
        ContinueWidget.refresh(this);
        if(fromSelection){selection.clear();}
        filter();
    }
    private void bindBadges(BookBadges badges,Book book){
        badges.bind(this,book,rowFiles.get(book.identity).size(),
            selecting()||deleting?null:()->showBookCopies(book),sampleWorker,rules,readingStatus);
    }
    private void chooseEditionSource(List<Book> copies){
        if(copies.size()==1){chooseEdition(copies.get(0));return;}
        String[] paths=new String[copies.size()];
        for(int i=0;i<copies.size();i++)paths[i]=displayPath(copies.get(i))+"\n"+editionPlace(copies.get(i));
        dialog().setTitle(R.string.edition_source).setItems(paths,(d,i)->chooseEdition(copies.get(i)))
            .setNegativeButton(R.string.cancel,null).show();
    }

    private void chooseEdition(Book source){
        List<Book> options=new ArrayList<>();
        for(Book file:sourceBooks.values()){
            if(!file.identity.equals(source.identity)&&!shelves.archive.contains(file.identity)&&
                visibleSource(file)&&EditionSession.text(file))options.add(bookEdits.apply(file));
        }
        String title=CatalogRules.normalize(CoverSearch.clean(source.displayTitle()));
        options.sort(Comparator.comparingInt((Book b)->title.equals(CatalogRules.normalize(CoverSearch.clean(b.displayTitle())))?0:
            !source.author.isEmpty()&&source.author.equalsIgnoreCase(b.author)?1:2).thenComparing(Book::displayTitle));
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText search=dialogInput(getString(R.string.edition_find));
        form.addView(search);
        ListView list=new ListView(this);
        list.setDivider(null);
        TextView empty=label(getString(R.string.edition_empty),15,MUTED);
        empty.setPadding(dp(20),dp(14),dp(20),dp(14));
        form.addView(empty);
        form.addView(list,new LinearLayout.LayoutParams(-1,Math.min(dp(360),getResources().getDisplayMetrics().heightPixels/3)));
        list.setEmptyView(empty);
        List<Book> shown=new ArrayList<>(options);
        BaseAdapter rows=new BaseAdapter(){
            public int getCount(){return shown.size();}
            public Object getItem(int i){return shown.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                Book b=shown.get(i);
                LinearLayout row;
                if(recycled==null){
                    row=new LinearLayout(LibraryActivity.this);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(dp(22),dp(10),dp(22),dp(10));
                    row.addView(label("",16,INK));
                    row.addView(label("",13,MUTED));
                }else row=(LinearLayout)recycled;
                ((TextView)row.getChildAt(0)).setText(b.displayTitle());
                ((TextView)row.getChildAt(1)).setText(b.author.isEmpty()?displayPath(b):getString(R.string.two_lines,b.author,displayPath(b)));
                return row;
            }
        };
        list.setAdapter(rows);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int count,int after){}
            public void onTextChanged(CharSequence s,int a,int before,int count){}
            public void afterTextChanged(Editable s){
                String query=CatalogRules.normalize(s.toString());
                shown.clear();
                for(Book b:options)if(b.searchText(LibraryActivity.this).contains(query))shown.add(b);
                rows.notifyDataSetChanged();
                list.setSelection(0);
            }
        });
        AlertDialog picker=dialog().setTitle(R.string.edition_choose).setView(form)
            .setNeutralButton(R.string.open_file,(d,w)->{if(pickFile(PICK_EDITION))editionSource=source;})
            .setNegativeButton(R.string.cancel,null).create();
        list.setOnItemClickListener((parent,v,i,id)->{
            Book target=shown.get(i);
            picker.dismiss();
            reviewEdition(source,target);
        });
        picker.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        picker.show();
    }

    private void reviewEdition(Book source,Book target){
        if(!EditionSession.text(target)||source.identity.equals(target.identity)){
            Toast.makeText(this,R.string.edition_unsupported,Toast.LENGTH_LONG).show();
            return;
        }
        compareEditions(Arrays.asList(target,source),false);
    }
    private String editionPlace(Book file){
        int progress=readingStatus.progress(file.identity);
        return readingStatus.isRead(file.identity)?getString(R.string.finished):
            progress>=0?progress+"%":getString(readingStatus.dates(file.identity).isEmpty()?R.string.edition_start:R.string.edition_saved);
    }
    private void choosePrimary(List<Book> files){
        String[] paths=new String[files.size()];
        for(int i=0;i<files.size();i++){
            Book file=files.get(i);
            paths[i]=displayPath(file)+(readingStatus.progress(file.identity)<0?"":"\n"+editionPlace(file));
        }
        dialog().setTitle(R.string.edition_primary).setItems(paths,(d,i)->{
            List<Book> sorted=new ArrayList<>(files);
            sorted.add(0,sorted.remove(i));
            compareEditions(sorted,true);
        }).setNegativeButton(R.string.cancel,null).show();
    }
    private void editionError(){
        Toast.makeText(this,R.string.edition_error,Toast.LENGTH_LONG).show();
    }
    private void compareEditions(List<Book> files,boolean copies){
        if(editionSession!=null)editionSession.close();
        AlertDialog busy=dialog().setMessage(R.string.edition_compare)
            .setNegativeButton(R.string.cancel,(d,w)->editionSession.close())
            .setOnCancelListener(d->editionSession.close()).show();
        editionSession=new EditionSession(this,worker,files,copies,info->{
            if(isDestroyed()||isFinishing())return;
            busy.dismiss();
            if(info==null){editionError();return;}
            showEditionReview(files,info,editionSession);
        });
    }
    private void showEditionReview(List<Book> files,JSONObject info,EditionSession session){
        boolean exact=info.optBoolean("exact");
        JSONArray books=info.optJSONArray("books");
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22),dp(4),dp(22),dp(6));
        RadioGroup positions=new RadioGroup(this);
        int selected=0;
        for(int i=0;i<files.size();i++){
            Book file=files.get(i);
            JSONObject state=books.optJSONObject(i);
            TextView heading=label(getString(i==0?R.string.edition_target:R.string.edition_other),13,GREEN);
            heading.setPadding(0,dp(12),0,dp(2));
            panel.addView(heading);
            if(!exact||i==0){
                TextView name=label(file.displayTitle(),16,INK);
                themedText(name,INK,Typeface.BOLD);
                panel.addView(name);
            }
            panel.addView(label(displayPath(file),14,MUTED));
            panel.addView(label(getString(R.string.edition_notes,state.optInt("count")),14,INK));
            JSONArray examples=state.optJSONArray("examples");
            for(int n=0;n<examples.length();n++){
                String excerpt=examples.optString(n).trim();
                if(excerpt.isEmpty())continue;
                TextView line=label(excerpt,13,MUTED);
                line.setSingleLine(true);line.setEllipsize(TextUtils.TruncateAt.END);
                panel.addView(line);
            }
            if(i==0||state.optBoolean("position")){
                RadioButton option=new RadioButton(this);
                option.setId(View.generateViewId());
                option.setTag(i);
                option.setText(getString(exact?R.string.two_lines:R.string.pair_dot,
                    exact?displayPath(file):getString(i==0?R.string.edition_target:R.string.edition_other),
                    state.optBoolean("position")?editionPlace(file):getString(R.string.edition_start)));
                option.setTextSize(15);
                option.setMinHeight(dp(48));
                option.setPadding(dp(6),dp(4),0,dp(4));
                themedText(option,INK,Typeface.NORMAL);
                positions.addView(option);
                if(state.optBoolean("position")&&(!books.optJSONObject(selected).optBoolean("position")||
                        readingStatus.progress(file.identity)>readingStatus.progress(files.get(selected).identity)))selected=i;
            }
        }
        TextView total=label(getString(R.string.edition_total,info.optInt("total")),15,INK);
        total.setPadding(0,dp(14),0,dp(6));
        panel.addView(total);
        if(info.optInt("missed")>0)panel.addView(label(getString(R.string.edition_missing,info.optInt("missed")),14,MUTED));
        if(!exact&&books.optJSONObject(1).optBoolean("hadPosition"))
            panel.addView(label(getString(books.optJSONObject(1).optBoolean("position")?
                R.string.edition_found:R.string.edition_not_found),14,INK));
        if(positions.getChildCount()>1){
            addFieldLabel(panel,getString(R.string.edition_position));
            panel.addView(positions);
        }
        positions.check(positions.findViewWithTag(selected).getId());
        TextView archive=label(getString(exact?R.string.edition_archive:R.string.edition_replace_archive),14,MUTED);
        archive.setPadding(0,dp(12),0,0);
        panel.addView(archive);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(panel);
        AlertDialog review=dialog().setTitle(exact?R.string.edition_merge:R.string.edition_change).setView(scroll)
            .setNegativeButton(R.string.cancel,null)
            .setPositiveButton(exact?R.string.edition_confirm:R.string.edition_switch,null).show();
        review.setOnDismissListener(d->session.close());
        // Keep the draft behind the picker and review until the replacement succeeds.
        CoverEdit origin=coverEdit;
        Runnable apply=()->{
            int choice=(Integer)positions.findViewById(positions.getCheckedRadioButtonId()).getTag();
            review.setOnDismissListener(null);
            review.dismiss();
            AlertDialog busy=dialog().setMessage(R.string.edition_apply).setCancelable(false).show();
            session.commit(choice,ok->{
                if(isDestroyed()||isFinishing())return;
                busy.dismiss();
                if(!ok){editionError();return;}
                if(origin!=null&&origin==coverEdit)origin.editor.dismiss();
                Book target=files.get(0);
                List<String> old=new ArrayList<>();
                for(int i=1;i<files.size();i++)old.add(files.get(i).identity);
                shelves.consolidate(old,target.identity);
                if(choice!=0)readingStatus.copyStatus(files.get(choice).identity,target.identity);
                selection.clear();
                filter();
                open(target);
            });
        };
        review.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(origin==null||!origin.dirty.getAsBoolean()){apply.run();return;}
            dialog().setMessage(R.string.edition_discard_edits)
                .setNegativeButton(R.string.edition_back_to_edit,(d,w)->review.dismiss())
                .setPositiveButton(exact?R.string.edition_confirm:R.string.edition_switch,(d,w)->apply.run()).show();
        });
    }
    private void showBookCopies(Book book){
        List<Book> group=rowFiles.get(book.identity);
        if(group==null||group.size()<2)return;
        List<Book> files=new ArrayList<>(group);
        String[] paths=new String[files.size()];
        for(int i=0;i<files.size();i++){
            Book file=files.get(i);
            int progress=readingStatus.progress(file.identity);
            String status=readingStatus.isRead(file.identity)?getString(R.string.finished):
                progress>=0?progress+"%":readingStatus.dates(file.identity).isEmpty()?"":getString(R.string.copy_opened);
            paths[i]=displayPath(file)+(status.isEmpty()?"":"\n"+status);
        }
        ArrayAdapter<String> choices=new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,paths){
            @Override public View getView(int i,View recycled,ViewGroup parent){
                TextView path=recycled==null?label("",15,INK):(TextView)recycled;
                path.setPadding(dp(24),dp(13),dp(24),dp(13));
                path.setMinHeight(dp(48));
                path.setGravity(Gravity.CENTER_VERTICAL);
                path.setText(getItem(i));
                return path;
            }
        };
        AlertDialog.Builder chooser=dialog().setTitle(R.string.copy_choose)
            .setAdapter(choices,(dialog,i)->copyActions(files.get(i)))
            .setNeutralButton(R.string.cancel,null);
        if(!archiveScope&&EditionSession.mergeable(book))
            chooser.setPositiveButton(R.string.choose_main_file,(d,w)->choosePrimary(files));

        chooser.show();
    }
    private void copyActions(Book file){
        String[] actions={getString(R.string.open_copy),getString(archiveScope?R.string.restore_from_archive:R.string.archive_copy),
            getString(R.string.delete_copy)};
        dialog().setTitle(displayPath(file)).setItems(actions,(d,i)->{
            if(i==0)open(file);
            else if(i==1)archiveBooks(Collections.singleton(file.identity));
            else confirmDelete(Collections.singletonList(file),false,getString(R.string.delete_copy_warning,displayPath(file)));
        }).setNegativeButton(R.string.cancel,null).show();
    }
    private String displayPath(Book book){
        if(BookImport.isLocalCopy(this,book))return getString(R.string.private_import,book.name);
        if(LibraryTransfer.isStored(this,book)){
            String folder=new File(book.location).getParentFile().getName();
            return book.name+"  #"+folder.substring(0,Math.min(6,folder.length()));
        }
        if(book.location.startsWith(getFilesDir().getAbsolutePath()+"/"))return book.name+" — "+book.subtitle(this);
        String root=Environment.getExternalStorageDirectory().getAbsolutePath()+"/";
        String path=downloadPaths.getOrDefault(book.identity,book.identity);
        if(path.startsWith(root))return path.substring(root.length());
        return path.startsWith("/")?path:book.name+" — "+book.subtitle(this);
    }
    private void setShowCopies(boolean value){
        LibraryAnchor anchor=captureAnchor();
        showCopies=value;
        getPreferences(0).edit().putBoolean("show-copies",value).apply();
        filter();restoreAnchor(anchor,true);
    }
    private static boolean defaultDescending(int order){return order==0||order==3||order==4;}
    private String sortName(int order){return getString(SORT_OPTIONS[order]);}
    private void chooseSort(){
        hideKeyboard();query.clearFocus();
        BookActions menu=new BookActions(getString(R.string.sort),false);
        boolean manual=!filtered()&&!searching;
        boolean custom=manual&&(inLibrary()||shelfKey!=null)&&customOrder(shelfKey);
        if(inLibrary()&&manual){
            if(topLevelRows.size()>1||!libraryOrder.isEmpty())
                menu.choice(getString(R.string.library_order),custom,this::chooseOrder);
            if(topLevelRows.stream().anyMatch(row->row.isCollection()&&row.members.size()>1&&row.localCount()==row.members.size()&&!SmartShelves.isSmart(row.special)))
                menu.add(getString(R.string.custom_order),this::chooseShelfToArrange);
        }
        if(LibraryShelves.special(shelfKey)){
            if(manual&&shown.size()>1){
                menu.add(getString(R.string.arrange_shelf),this::arrangeShelf);
                menu.show();
            }
            return;
        }
        if(shelfKey!=null&&!browsingFolders()&&!SmartShelves.isSmart(shelfKey)&&manual&&(shown.size()>1||custom))
            menu.choice(getString(R.string.shelf_manual_order),custom,this::chooseOrder);
        if(menu.rows.getChildCount()>0)settingsDivider(menu.rows);
        for(int i=0;i<SORT_OPTIONS.length;i++){
            int next=i;
            menu.choice(sortName(i),i==sortOrder&&!custom,()->setSort(next,next==sortOrder?sortDescending:defaultDescending(next)));
        }
        if(custom){menu.show();return;}
        settingsDivider(menu.rows);
        boolean alpha=sortOrder==1||sortOrder==2;
        menu.choice(getString(alpha?R.string.order_az:R.string.order_old),!sortDescending,()->setSort(sortOrder,false));
        menu.choice(getString(alpha?R.string.order_za:R.string.order_new),sortDescending,()->setSort(sortOrder,true));
        menu.show();
    }
    private void setSort(int order,boolean descending){
        SharedPreferences.Editor prefs=getPreferences(0).edit();
        if(!searching&&!filtered()){
            if(inLibrary())prefs.putBoolean("library-order-active",false);
            else if(shelfKey!=null&&customOrder(shelfKey))prefs.putBoolean("shelf-order-active:"+shelfKey,false);
        }
        sortOrder=order;
        sortDescending=descending;
        prefs.putInt("sort",order).putBoolean("sort-descending",descending).apply();
        filter();
        list.setSelection(0);
    }
    private void chooseShelfToArrange(){
        List<LibraryRow> candidates=new ArrayList<>();
        for(LibraryRow row:topLevelRows)
            if(row.isCollection()&&!SmartShelves.isSmart(row.special)&&row.members.size()>1&&row.localCount()==row.members.size())candidates.add(row);
        if(candidates.isEmpty()){
            dialog().setTitle(R.string.custom_order).setMessage(R.string.no_shelves_to_order)
                .setPositiveButton(android.R.string.ok,null).show();
            return;
        }
        ExpandableListView picker=new ExpandableListView(this);
        picker.setGroupIndicator(null);
        picker.setDividerHeight(0);
        picker.setAdapter(new ShelfChoices(candidates));
        AlertDialog chooser=dialog().setTitle(R.string.choose_order_shelf).setView(picker)
            .setNegativeButton(R.string.cancel,null).create();
        picker.setOnGroupClickListener((parent,view,index,id)->{
            chooser.dismiss();
            openShelf(candidates.get(index));
            arrangeShelf();
            return true;
        });
        picker.setOnChildClickListener((parent,view,index,child,id)->{
            chooser.dismiss();
            LibraryRow row=candidates.get(index);
            openShelf(row);
            arrangeShelf(row.members.get(child).identity);
            return true;
        });
        chooser.show();
    }

    private final class ShelfChoices extends BaseExpandableListAdapter {
        private final List<LibraryRow> choices;
        ShelfChoices(List<LibraryRow> choices){this.choices=choices;}
        public int getGroupCount(){return choices.size();}
        public LibraryRow getGroup(int group){return choices.get(group);}
        public int getChildrenCount(int group){return getGroup(group).members.size();}
        public Book getChild(int group,int child){return getGroup(group).members.get(child);}
        public long getGroupId(int group){return group;}
        public long getChildId(int group,int child){return child;}
        public boolean hasStableIds(){return false;}
        public boolean isChildSelectable(int group,int child){return true;}
        public View getGroupView(int group,boolean expanded,View recycled,ViewGroup parent){
            ShelfChoice line=recycled==null?new ShelfChoice(true):(ShelfChoice)recycled;
            LibraryRow row=getGroup(group);
            boolean favorite=LibraryShelves.FAVORITES.equals(row.special);
            line.stack.setVisibility(favorite?View.GONE:View.VISIBLE);
            line.jacket.setVisibility(favorite?View.VISIBLE:View.GONE);
            if(!favorite)line.stack.bind(row.members,covers,rules);
            line.name.setText(row.title);
            String kind=row.special!=null?"":getString(row.series!=null?R.string.series:R.string.group);
            String total=getString(row.series!=null?R.string.volumes_count:R.string.books_count,row.members.size());
            line.caption.setText(kind.isEmpty()?total:getString(R.string.pair_dash,kind,total));
            line.arrow.setRotation(expanded?90:0);
            line.arrow.setContentDescription(getString(expanded?R.string.collapse_shelf:R.string.expand_shelf,row.title));
            line.arrow.setOnClickListener(v->{
                ExpandableListView picker=(ExpandableListView)parent;
                if(picker.isGroupExpanded(group))picker.collapseGroup(group);
                else picker.expandGroup(group,true);
            });
            return line;
        }
        public View getChildView(int group,int child,boolean last,View recycled,ViewGroup parent){
            ShelfChoice line=recycled==null?new ShelfChoice(false):(ShelfChoice)recycled;
            Book book=getChild(group,child);
            line.name.setText(book.displayTitle());
            line.caption.setText(ShelfOrderDialog.byline(LibraryActivity.this,book));
            line.number.setText(String.valueOf(child+1));
            covers.bind(line.image,book,rules);
            return line;
        }
    }

    private final class ShelfChoice extends LinearLayout {
        final TextView name,caption,number;
        final FrameLayout jacket;
        final ImageView image;
        LibraryCoverTile.CoverStack stack;
        ImageButton arrow;
        ShelfChoice(boolean header){
            super(LibraryActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(header?20:44),dp(6),dp(10),dp(6));
            if(!header)setBackgroundColor(ReadingAppearance.mix(appearance.paper,appearance.accent,.045f));
            int width=dp(header?38:29),height=dp(header?52:41);
            jacket=new FrameLayout(getContext());
            jacket.setBackground(shape(appearance.control,4));
            jacket.setClipToOutline(true);
            number=label("",12,GREEN);number.setGravity(Gravity.CENTER);
            jacket.addView(number,-1,-1);
            image=new ImageView(getContext());
            image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            image.setScaleType(header?ImageView.ScaleType.CENTER_INSIDE:ImageView.ScaleType.CENTER_CROP);
            jacket.addView(image,-1,-1);
            addView(jacket,width,height);
            if(header){
                image.setImageResource(R.drawable.library_star);
                image.setColorFilter(appearance.accent);
                stack=new LibraryCoverTile.CoverStack(LibraryActivity.this,true);
                addView(stack,width,height);
            }
            LinearLayout labels=new LinearLayout(getContext());
            labels.setOrientation(VERTICAL);
            labels.setPadding(dp(12),0,dp(6),0);
            name=label("",header?16:14,INK);
            if(header)themedText(name,INK,Typeface.BOLD);
            name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);
            caption=label("",13,MUTED);caption.setSingleLine();caption.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(name);labels.addView(caption);
            addView(labels,new LayoutParams(0,-2,1));
            if(header){
                arrow=new ImageButton(getContext(),null,android.R.attr.borderlessButtonStyle);
                arrow.setImageResource(R.drawable.library_disclosure);
                arrow.setColorFilter(appearance.accent);
                arrow.setFocusable(false);
                addView(arrow,dp(48),dp(48));
            }
        }
    }

    private void arrangeShelf(){arrangeShelf(null);}
    private void arrangeShelf(String focusId){
        String key=shelfKey;
        if(key==null||filtered()||searching||shown.size()<2)return;
        Map<String,List<Book>> files=new HashMap<>(rowFiles);
        ShelfOrderDialog.show(this,shown,covers,rules,focusId,ordered->{
            List<String> ids=new ArrayList<>();
            for(Book book:ordered)for(Book file:files.get(book.identity))ids.add(file.identity);
            shelves.reorder(key,ids);
            if(!LibraryShelves.special(key))getPreferences(0).edit().remove("shelf-order-active:"+key).apply();
            LibraryAnchor anchor=captureAnchor();
            filter();restoreAnchor(anchor,true);
        });
    }
    private void downloadSeries(String key,String title){
        cloudDownloads.confirm(key,title,()->{
            refreshTransferredState();
            refreshCloud();
        });
    }
    private void showShelfActions(View anchor,LibraryRow row){
        PopupMenu menu=new PopupMenu(menuContext(),anchor);
        menuAction(menu,getString(R.string.open_shelf),()->openShelf(row));
        if(row.series!=null&&row.localCount()<row.members.size())
            menuAction(menu,getString(R.string.sync_download_all),()->downloadSeries(row.series,row.title));
        if(SmartShelves.isSmart(row.special)){
            SmartShelves.Rule rule=smart.rules.get(row.special);
            menuAction(menu,getString(R.string.smart_edit),()->editSmart(rule));
            menuAction(menu,getString(R.string.smart_remove),()->deleteSmart(rule));
        }
        else if(!filtered()&&row.localCount()>1)menuAction(menu,getString(R.string.arrange_shelf),()->{openShelf(row);arrangeShelf();});
        if(row.special==null){
            Set<String> ids=new LinkedHashSet<>();
            for(Book book:row.members)if(!(book instanceof CloudLibrary.Remote))
                for(Book file:rowFiles.get(book.identity))ids.add(file.identity);
            if(!ids.isEmpty())shelfActions(menu,ids);
        }
        menu.show();
    }
    private boolean inLibrary(){return !archiveScope&&shelfKey==null;}
    private boolean seriesShelf(){return shelfKey!=null&&shelfKey.startsWith("series:");}

    private void updateScopeHeader(){
        boolean shelf=shelfKey!=null;
        headingTitle.setMaxLines(shelf&&!browsingFolders()?2:1);
        headingTitle.setEllipsize(browsingFolders()?TextUtils.TruncateAt.START:TextUtils.TruncateAt.END);
        if(browsingFolders())shelfTitle=folderPath.isEmpty()?getString(R.string.folder_view):folderIndex.title(folderPath);
        backButton.setContentDescription(getString(browsingFolders()&&!folderPath.isEmpty()?R.string.folder_up:R.string.back_to_library));
        backButton.setTooltipText(backButton.getContentDescription());
        if(LibraryShelves.special(shelfKey))shelfTitle=getString(LibraryShelves.QUEUE.equals(shelfKey)?R.string.reading_queue:R.string.favorites);
        headingTitle.setText(shelf?shelfTitle:getString(archiveScope?R.string.archive:R.string.library));
        backButton.setVisibility(inLibrary()?View.GONE:View.VISIBLE);
        libraryTools.setVisibility(shelf?View.GONE:View.VISIBLE);
        smartMenu.setVisibility(SmartShelves.isSmart(shelfKey)?View.VISIBLE:View.GONE);
        if(SmartShelves.isSmart(shelfKey)){
            smartMenu.setContentDescription(getString(R.string.smart_actions,shelfTitle));
            smartMenu.setTooltipText(smartMenu.getContentDescription());
        }
        shelfLabel.setVisibility(shelf?View.VISIBLE:View.GONE);
        shelfLabel.setText(SmartShelves.isSmart(shelfKey)?R.string.smart_shelf:seriesShelf()?R.string.series:R.string.group);
        int hint=browsingFolders()?R.string.folder_search:shelf?R.string.shelf_search:R.string.library_search_hint;
        query.setHint(getResources().getConfiguration().fontScale>1.35f?R.string.search_short:hint);
    }

    private void enterScope(){
        dismissNotice.run();
        libraryQuery=query.getText().toString();
        libraryAnchor=captureAnchor();
        hideKeyboard();query.clearFocus();
        updateScopeHeader();
        query.setText("");
        list.setSelectionFromTop(0,0);
    }

    private void browseFolders(){
        if(!inLibrary())return;
        folderIndex=new LibraryFolders(this,bookFolders,scanDevice());
        shelfKey="folders";
        enterScope();
        animateShelf(1);
    }

    private void openFolder(LibraryFolders.Row child){
        if(deleting)return;
        if(child.denied){pickBookFolder();return;}
        LibraryAnchor anchor=captureAnchor();
        if(anchor!=null)folderAnchors.put(folderPath,anchor);
        folderPath=child.path;
        updateScopeHeader();
        hideKeyboard();query.clearFocus();
        filter();list.setSelectionFromTop(0,0);
        animateShelf(1);
    }

    private void openArchive(){
        if(!inLibrary())return;
        archiveScope=true;selection.clear();
        enterScope();
    }

    private LibraryFolders smartFolders(){
        if(smartFolders==null)smartFolders=new LibraryFolders(this,bookFolders,scanDevice());
        return smartFolders;
    }

    private boolean smartMatch(SmartShelves.Rule rule,List<Book> files,Map<String,List<String>> groups,long now){
        return rule.accepts(rule.status==StatusFilter.ALL?-1:readingProgress(files),rule.days==0?-1:firstAdded(files),now)
            &&rule.includes(this,files,rule.folder.isEmpty()?null:smartFolders(),groups);
    }

    private void smartActions(View anchor,SmartShelves.Rule rule,Runnable close){
        PopupMenu menu=new PopupMenu(menuContext(),anchor);
        menuAction(menu,getString(R.string.smart_edit),()->{close.run();editSmart(rule);});
        menuAction(menu,getString(R.string.smart_remove),()->{close.run();deleteSmart(rule);});
        menu.show();
    }

    private void deleteSmart(SmartShelves.Rule rule){
        SmartShelfDialog.confirmDelete(this,smart,rule,()->{
            if(rule.key.equals(shelfKey))leaveScope();else filter();
        });
    }

    private void editSmart(SmartShelves.Rule original){
        // The editor previews the entire local library, independent of the current search or shelf.
        Map<String,List<Book>> rows=new LinkedHashMap<>();
        for(Book source:sourceBooks.values()){
            Book book=libraryBook(source);
            if(visibleSource(book)&&!shelves.archive.contains(book.identity))addVersion(rows,book);
        }
        Map<String,List<String>> groups=groupMemberships();
        new SmartShelfDialog(this,smart,smartFolders(),sourceBooks.values(),original,query.getText().toString(),statusFilter)
            .show(rule->{
                int count=0;
                long now=System.currentTimeMillis();
                for(List<Book> files:rows.values())if(smartMatch(rule,files,groups,now))count++;
                return count;
            },rule->{
                if(rule==null){
                    if(SmartShelves.isSmart(shelfKey))leaveScope();else filter();
                }else if(rule.key.equals(shelfKey)){
                    shelfTitle=rule.name;
                    statusFilter=StatusFilter.ALL;
                    updateScopeHeader();
                    query.setText("");
                    list.setSelection(0);
                }else if(original==null)openSmart(rule);
                else filter();
                if(rule!=null&&rule.pinned&&(original==null||!original.pinned)){
                    // A newly pinned collection may sit above the previous scroll
                    // anchor or be hidden by the search that created it.
                    LibraryAnchor pinned=new LibraryAnchor("expanded:"+rule.key,0,0);
                    if(rule.key.equals(shelfKey)){
                        parentStatus=StatusFilter.ALL;
                        libraryQuery="";
                        libraryAnchor=pinned;
                    }else{
                        statusFilter=StatusFilter.ALL;
                        query.setText("");
                        restoreAnchor(pinned,true);
                    }
                }
            });
    }

    private void openSmart(SmartShelves.Rule rule){
        parentStatus=statusFilter;
        statusFilter=StatusFilter.ALL;
        shelfKey=rule.key;
        shelfTitle=rule.name;
        enterScope();
        animateShelf(1);
    }

    private void openShelf(LibraryRow row){
        if(SmartShelves.isSmart(row.special)){openSmart(smart.rules.get(row.special));return;}
        shelfKey=row.key();
        shelfTitle=row.title;
        enterScope();
        animateShelf(1);
    }

    private void animateShelf(int direction){
        list.animate().cancel();
        if(!ValueAnimator.areAnimatorsEnabled()){list.setAlpha(1f);list.setTranslationX(0);return;}
        list.setTranslationX(direction*dp(18));
        list.setAlpha(.65f);
        list.animate().translationX(0).alpha(1f).setDuration(150).setInterpolator(new DecelerateInterpolator()).start();
    }

    private void leaveScope(){
        if(deleting||inLibrary())return;
        if(browsingFolders()){
            if(query.length()>0){hideKeyboard();query.clearFocus();query.setText("");return;}
            if(!folderPath.isEmpty()){
                folderPath=LibraryFolders.up(folderPath);
                updateScopeHeader();
                filter();
                list.setSelectionFromTop(0,0);
                restoreAnchor(folderAnchors.remove(folderPath),true);
                animateShelf(-1);
                return;
            }
            folderIndex=null;folderAnchors.clear();
        }
        boolean shelf=shelfKey!=null;
        if(!shelf)selection.clear();
        if(SmartShelves.isSmart(shelfKey))statusFilter=parentStatus;
        archiveScope=false;shelfKey=null;shelfTitle=null;
        updateScopeHeader();
        hideKeyboard();query.clearFocus();query.setText(libraryQuery);restoreAnchor(libraryAnchor,true);
        if(shelf)animateShelf(-1);
    }

    private void setLibraryMode(LibraryMode mode){
        if(libraryMode==mode)return;
        LibraryAnchor anchor=captureAnchor();
        libraryMode=mode;
        getPreferences(0).edit().putString("library-view",mode.name()).apply();
        updateListDivider();
        rebuildVisibleRows();
        adapter.notifyDataSetChanged();
        restoreAnchor(anchor,false);
    }

    private void updateListDivider(){list.setDividerHeight(libraryMode==LibraryMode.COVERS?0:dp(4));}

    private int coverColumns(int width){
        float scale=Math.max(1f,getResources().getConfiguration().fontScale);
        boolean tablet=getResources().getConfiguration().smallestScreenWidthDp>=600&&width>=dp(600);
        int target=dp(Math.round((tablet?130:110)*Math.min(scale,1.5f)));
        int count=tablet?Math.round((width-dp(22))/(float)target):(width-dp(20))/target;
        return Math.max(1,Math.min(tablet?10:6,count));
    }

    private void adaptCoverColumns(){
        int next=coverColumns(list.getWidth());
        if(isDestroyed()||list.getWidth()==0||next==coverColumns)return;
        LibraryAnchor anchor=captureAnchor();
        coverColumns=next;
        if(libraryMode==LibraryMode.COVERS){
            adapter.notifyDataSetChanged();
            restoreAnchor(anchor,false);
        }
    }

    private LibraryAnchor captureAnchor(){
        int visible=list.getFirstVisiblePosition();
        if(visible>=adapter.getCount())return null;
        int index=adapter.libraryIndex(visible);
        View first=list.getChildAt(0);
        int top=first==null?0:first.getTop()-list.getPaddingTop();
        if(visible<folders.size())return new LibraryAnchor("folder:"+folders.get(visible).path,visible,top);
        return new LibraryAnchor(libraryRows.get(index).rowKey(),index,top);
    }

    private void restoreAnchor(LibraryAnchor anchor,boolean keepOffset){
        if(anchor==null)return;
        if(anchor.key.startsWith("folder:")){
            int row=Math.min(anchor.index,Math.max(0,folders.size()-1));
            for(int i=0;i<folders.size();i++)if(anchor.key.equals("folder:"+folders.get(i).path)){row=i;break;}
            list.setSelectionFromTop(row,keepOffset?anchor.top:0);
            return;
        }
        if(libraryRows.isEmpty())return;
        int index=Math.min(anchor.index,libraryRows.size()-1);
        for(int i=0;i<libraryRows.size();i++)if(libraryRows.get(i).rowKey().equals(anchor.key)){
            index=i;break;
        }
        list.setSelectionFromTop(adapter.displayIndex(index),keepOffset?anchor.top:0);
    }
    private void showSources(){
        hideKeyboard();query.clearFocus();
        new LibrarySettings(true).show();
    }

    private void showLibrarySettings(){
        hideKeyboard();query.clearFocus();
        new LibrarySettings().show();
    }

    private boolean usesLauncherAliasAsTaskRoot(){
        ActivityManager manager=getSystemService(ActivityManager.class);
        for(ActivityManager.AppTask task:manager.getAppTasks()){
            ActivityManager.RecentTaskInfo info=task.getTaskInfo();
            if(info==null||info.id!=getTaskId()||info.baseIntent==null)continue;
            return LauncherIcon.current(this).component(this).equals(info.baseIntent.getComponent());
        }
        return false;
    }

    private void completeLauncherIconChange(){
        String selection=getIntent().getStringExtra(CHANGE_LAUNCHER_ICON);
        getIntent().removeExtra(CHANGE_LAUNCHER_ICON);
        try{LauncherIcon.valueOf(selection).select(this);}
        catch(RuntimeException failure){
            Toast.makeText(this,R.string.launcher_icon_failed,Toast.LENGTH_SHORT).show();
        }
        query.setText(getIntent().getStringExtra("launcher-settings-search"));
        librarySettings.post(()->{
            if(isFinishing()||isDestroyed())return;
            LibrarySettings settings=new LibrarySettings();
            settings.iconsOpen=true;
            settings.notesOpen=getIntent().getBooleanExtra("launcher-settings-notes",false);
            settings.show();
            settings.showApp();
        });
    }

    private LibrarySettings visibleSettings;

    @Override void applyAppearance(JSONObject options){
        ReadingAppearance previous=appearance;
        super.applyAppearance(options);
        if(appearance!=previous&&visibleSettings!=null)visibleSettings.refreshTheme();
    }

    final class LibrarySettings {
        private final LinearLayout form=new LinearLayout(LibraryActivity.this);
        private final ScrollView scroll=new ScrollView(LibraryActivity.this);
        private final android.app.Dialog panel;
        private final TextView sheetTitle;
        private final ImageButton up;
        private final boolean sources;
        private boolean directSearch;
        private NetworkLibrary network;
        private int page;
        private boolean checking,notesOpen,iconsOpen;
        private int updateStatus;
        private AppUpdates.Release release=AppUpdates.cached(LibraryActivity.this);
        private TextView status,notes;
        private Button check,download,whatsNew;
        private LinearLayout iconChoices;
        private Button iconToggle;

        LibrarySettings(){this(false);}

        LibrarySettings(boolean sources){
            this.sources=sources;
            panel=new android.app.Dialog(LibraryActivity.this);
            panel.requestWindowFeature(Window.FEATURE_NO_TITLE);
            panel.setCanceledOnTouchOutside(true);
            LinearLayout body=new LinearLayout(LibraryActivity.this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(18),dp(12),dp(18),dp(18));
            LinearLayout bar=new LinearLayout(LibraryActivity.this);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            up=iconButton(R.drawable.library_back,getString(R.string.back_to_library_settings),this::goBack);
            bar.addView(up,new LinearLayout.LayoutParams(dp(42),dp(44)));
            sheetTitle=new TextView(LibraryActivity.this);
            sheetTitle.setTextSize(20);
            themedText(sheetTitle,INK,Typeface.BOLD);
            sheetTitle.setPadding(dp(8),dp(8),dp(6),dp(8));
            if(Build.VERSION.SDK_INT>=28)sheetTitle.setAccessibilityHeading(true);
            bar.addView(sheetTitle,new LinearLayout.LayoutParams(0,-2,1));
            ImageButton close=iconButton(R.drawable.library_close,getString(R.string.done),panel::dismiss);
            for(ImageButton icon:new ImageButton[]{up,close})icon.setBackground(buttonBackground(Color.TRANSPARENT,appearance.pressed,22));
            bar.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
            body.addView(bar,new LinearLayout.LayoutParams(-1,-2));
            form.setOrientation(LinearLayout.VERTICAL);
            form.setPadding(0,dp(8),0,dp(4));
            scroll.addView(form);
            body.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
            panel.setContentView(body);
            Window window=panel.getWindow();
            window.setGravity(Gravity.BOTTOM);
            window.setBackgroundDrawable(shape(appearance.paper,22));
            window.setDimAmount(panelDim(.28f));
            WindowManager.LayoutParams layout=window.getAttributes();
            layout.y=dp(10);
            window.setAttributes(layout);
        }

        void refreshTheme(){
            Window window=panel.getWindow();
            window.setBackgroundDrawable(shape(appearance.paper,22));
            window.setDimAmount(panelDim(.28f));
            repaint(window.getDecorView());
        }

        void show(){
            if(directSearch)openNetwork();else if(sources)showSourcesHome();else showHome();
            panel.show();
            visibleSettings=this;
            int width=dp(Math.min(480,getResources().getConfiguration().screenWidthDp-20));
            panel.getWindow().setLayout(width,ViewGroup.LayoutParams.WRAP_CONTENT);
            if(Build.VERSION.SDK_INT>=33){
                android.window.OnBackInvokedDispatcher back=panel.getOnBackInvokedDispatcher();
                android.window.OnBackInvokedCallback callback=this::goBack;
                back.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback);
                panel.setOnDismissListener(d->{
                    if(visibleSettings==this)visibleSettings=null;
                    back.unregisterOnBackInvokedCallback(callback);
                });
            }else{
                panel.setOnDismissListener(d->{if(visibleSettings==this)visibleSettings=null;});
                panel.setOnKeyListener((d,key,event)->{
                    if(key!=KeyEvent.KEYCODE_BACK)return false;
                    if(event.getAction()==KeyEvent.ACTION_UP)goBack();
                    return true;
                });
            }
        }

        private void goBack(){
            if(network!=null){
                if(network.back())return;
                network.close();network=null;
                if(directSearch){panel.dismiss();return;}
                up.setContentDescription(getString(R.string.back_to_library_settings));
                showSourcesHome();
                return;
            }
            if(page==R.string.library_settings||page==R.string.book_sources)panel.dismiss();
            else if(page==R.string.library_grouping)showLayout();
            else if(page==R.string.open_source_licenses||page==R.string.support_tapex)showApp();
            else if(page==R.string.connected_book_folders&&!sources)showScanSettings();
            else if(sources)showSourcesHome();
            else showHome();
        }

        Button row(int label,Runnable action){return settingsLink(form,label,action);}
        void divider(){settingsDivider(form);}

        void openPage(int title){
            page=title;
            sheetTitle.setText(title);
            sheetTitle.requestLayout();
            panel.getWindow().setDimAmount(title==R.string.library_layout||title==R.string.library_grouping?.09f:panelDim(.28f));
            up.setVisibility(title==R.string.library_settings||title==R.string.book_sources?View.GONE:View.VISIBLE);
            form.removeAllViews();
            scroll.scrollTo(0,0);
        }

        Button link(int title,int icon,Runnable action){
            Button row=settingsLink(form,title,action);
            row.setMinHeight(dp(54));
            row.setCompoundDrawablePadding(dp(16));
            android.graphics.drawable.Drawable glyph=getDrawable(icon).mutate();
            bindAppearance(row,a->glyph.setTint(a.accent));
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(glyph,null,null,null);
            return row;
        }

        private void showHome(){
            openPage(R.string.library_settings);
            link(R.string.library_layout,R.drawable.library_layout,this::showLayout);
            link(R.string.reading_settings,R.drawable.reading_styles,()->ReadingSettingsActivity.openGlobal(LibraryActivity.this));
            link(R.string.library_scan_settings,R.drawable.library_refresh,this::showScanSettings);
            link(R.string.transfer_sync_title,R.drawable.library_transfer,()->openTransfer(null));
            settingsDivider(form);
            link(R.string.year_review,R.drawable.library_gift,()->{
                panel.dismiss();
                YearReview.show(LibraryActivity.this,readingStatus,sourceBooks,shareWorker);
            });
            Button app=link(R.string.library_app_settings,R.drawable.library_info,this::showApp);
            if(hasAppUpdate()){
                app.setContentDescription(getString(R.string.library_app_settings_update_available));
                bindAppearance(app,a->app.setTextColor(a.accent));
            }
        }

        private void addStartupChoices(){
            StartScreen[] options=StartScreen.values();
            String[] labels=new String[options.length];
            for(int i=0;i<options.length;i++)labels[i]=getString(options[i].label);
            Button start=link(R.string.start_screen,R.drawable.library_home,()->dialog()
                .setTitle(R.string.start_screen).setSingleChoiceItems(labels,startScreen().ordinal(),(d,index)->{
                    getPreferences(0).edit().putString("start-screen",options[index].name()).apply();
                    d.dismiss();
                    showLayout();
                }).show());
            String label=getString(R.string.start_screen);
            android.text.SpannableString caption=new android.text.SpannableString(label+"\n"+getString(startScreen().label));
            caption.setSpan(new android.text.style.RelativeSizeSpan(.84f),label.length()+1,caption.length(),0);
            caption.setSpan(new android.text.style.ForegroundColorSpan(appearance.muted),label.length()+1,caption.length(),0);
            start.setText(caption);
        }

        private void showSourcesHome(){
            openPage(R.string.book_sources);
            boolean enabled=scanDevice();
            Button discover=link(enabled?R.string.refresh_library:R.string.scan_find,
                enabled?R.drawable.library_refresh:R.drawable.library_search,()->{panel.dismiss();searchDevice();});
            if(!enabled){
                discover.setTypeface(discover.getTypeface(),Typeface.BOLD);
                bindAppearance(discover,a->discover.setTextColor(a.accent));
            }
            link(R.string.choose_book_folder,R.drawable.library_open_file,()->{panel.dismiss();pickBookFolder();});
            link(R.string.open_file,R.drawable.library_file,()->{panel.dismiss();pickFile();});
            link(R.string.net_find,R.drawable.library_network,this::openNetwork);
        }

        private void showScanSettings(){
            openPage(R.string.library_scan_settings);
            if(bookFolders.folders().isEmpty())
                link(R.string.connect_book_folder,R.drawable.library_open_file,()->{panel.dismiss();pickBookFolder();});
            else link(R.string.connected_book_folders,R.drawable.library_open_file,this::showBookFolders);
            libraryToggle(form,getString(R.string.scan_all_folders),scanDevice(),enabled->{
                panel.dismiss();
                if(enabled)requestAllFilesScan();
                else setDeviceScan(false);
            });
            link(R.string.scan_exclusions,R.drawable.library_exclude,()->{panel.dismiss();editRules();});
            link(R.string.refresh_library,R.drawable.library_refresh,()->{panel.dismiss();requestScan();});
            if(!scanReport.lines.isEmpty())link(R.string.scan_report,R.drawable.library_report,LibraryActivity.this::showScanReport);
        }

        private void openNetwork(){
            openPage(R.string.net_find);
            up.setContentDescription(getString(R.string.net_back));
            winter.catalog(true);
            network=new NetworkLibrary(LibraryActivity.this,form,scroll,sheetTitle,
                    ()->new ArrayList<>(sourceBooks.values()),book->{
                        panel.dismiss();
                        accept(book,true,null);
                    },()->winter.catalog(false));
            network.home(query.getText().toString().trim());
        }

        private void showBookFolders(){
            openPage(R.string.connected_book_folders);
            Set<Uri> grants=BookTreeSources.readGrants(getContentResolver());
            bookFolders.folders().forEach((tree,name)->{
                String label=grants.contains(tree)?name:getString(R.string.book_folder_disconnected,name);
                settingsAction(form,label,v->confirmDisconnect(tree,name));
            });
            settingsAction(form,getString(R.string.connect_book_folder),v->{panel.dismiss();pickBookFolder();});
        }

        private void confirmDisconnect(Uri tree,String name){
            dialog().setTitle(name).setMessage(R.string.disconnect_book_folder_detail)
                .setPositiveButton(R.string.disconnect_book_folder,(d,w)->{
                    bookFolders.disconnect(tree);
                    scan(false);
                    showBookFolders();
                }).setNegativeButton(R.string.cancel,null).show();
        }

        private void showLayout(){
            openPage(R.string.library_layout);
            LinearLayout choices=new LinearLayout(LibraryActivity.this);
            int[] labels={R.string.layout_list,R.string.library_view_covers,R.string.layout_compact};
            int[] icons={R.drawable.library_layout,R.drawable.library_grid,R.drawable.library_compact};
            android.content.res.Configuration config=getResources().getConfiguration();
            boolean vertical=(config.screenWidthDp-56)/config.fontScale<270;
            if(vertical)choices.setOrientation(LinearLayout.VERTICAL);
            for(LibraryMode mode:LibraryMode.values()){
                Button item=new Button(LibraryActivity.this);
                item.setAllCaps(false);item.setTextSize(vertical?15:13);
                if(vertical)item.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                item.setStateListAnimator(null);item.setBackgroundTintList(null);
                item.setText(vertical?mode.label:labels[mode.ordinal()]);
                item.setContentDescription(getString(mode.label));
                item.setSelected(mode==libraryMode);
                item.setCompoundDrawablePadding(dp(7));
                bindAppearance(item,a->{
                    boolean active=item.isSelected();
                    int tint=active?a.accent:a.muted;
                    android.graphics.drawable.Drawable icon=getDrawable(icons[mode.ordinal()]).mutate();
                    icon.setTint(tint);
                    if(vertical)item.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,null,null,null);
                    else item.setCompoundDrawablesRelativeWithIntrinsicBounds(null,icon,null,null);
                    item.setTextColor(tint);item.setTypeface(a.typeface,active?Typeface.BOLD:Typeface.NORMAL);
                    item.setBackground(buttonBackground(active?a.control:Color.TRANSPARENT,a.pressed,12));
                    item.setPadding(dp(vertical?12:2),dp(12),dp(vertical?8:2),dp(12));
                });
                item.setOnClickListener(v->{
                    setLibraryMode(mode);
                    for(int i=0;i<choices.getChildCount();i++){
                        View option=choices.getChildAt(i);
                        option.setSelected(option==item);repaint(option);
                    }
                });
                choices.addView(item,vertical?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-1,1));
            }
            choices.setBaselineAligned(false);
            form.addView(choices,new LinearLayout.LayoutParams(-1,-2));
            settingsDivider(form);
            link(R.string.library_grouping,R.drawable.library_folder_tree,this::showGrouping);
            addStartupChoices();
            settingsDivider(form);
            boolean enabled=getPreferences(0).getBoolean(WinterDecor.SNOW,true)||getPreferences(0).getBoolean(WinterDecor.LIGHTS,true);
            libraryToggle(form,getString(R.string.winter_effects),enabled,checked->{
                getPreferences(0).edit().putBoolean(WinterDecor.SNOW,checked).putBoolean(WinterDecor.LIGHTS,checked).apply();
                winter.refresh();
            });
        }

        private void showGrouping(){
            openPage(R.string.library_grouping);
            libraryToggle(form,getString(R.string.group_by_series),groupSeries,checked->{
                groupSeries=checked;getPreferences(0).edit().putBoolean("group-series",checked).apply();filter();
            });
            libraryToggle(form,getString(R.string.show_custom_groups),groupShelves,checked->{
                groupShelves=checked;getPreferences(0).edit().putBoolean("group-shelves",checked).apply();filter();
            });
            libraryToggle(form,getString(R.string.show_copies_separately),showCopies,LibraryActivity.this::setShowCopies);
        }

        private void showApp(){
            openPage(R.string.library_app_settings);
            AppUpdates.Release cached=AppUpdates.cached(LibraryActivity.this);
            if(cached!=null)release=cached;
            status=detail();
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            check=settingsLink(form,R.string.check_for_app_updates,this::checkNow);
            download=settingsAction(form,getString(R.string.download_app_update),v->download());
            settingsDivider(form);
            whatsNew=settingsLink(form,R.string.app_whats_new,()->{notesOpen=!notesOpen;renderApp();});
            notes=detail();
            if(BuildConfig.SHOW_SUPPORT){
                Button support=settingsLink(form,R.string.support_tapex,()->AuthorSupport.open(LibraryActivity.this,this));
                support.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_support_heart,0,
                    AuthorSupport.OPENS_SITE?R.drawable.support_external:0,0);
                support.setCompoundDrawablePadding(dp(9));
                bindAppearance(support,a->{
                    int color=a.dark?0xffffafa5:0xff9b332c;
                    support.setTextColor(color);
                    support.setTypeface(a.typeface,Typeface.BOLD);
                    support.setCompoundDrawableTintList(ColorStateList.valueOf(color));
                    support.setBackground(buttonBackground(a.dark?0x24ff998d:0x12b53730,a.pressed,12));
                });
            }
            settingsLink(form,R.string.app_feedback,()->Feedback.show(LibraryActivity.this,null));
            settingsDivider(form);
            iconToggle=settingsLink(form,R.string.launcher_icon,this::toggleIcons);
            iconChoices=new LinearLayout(LibraryActivity.this);
            iconChoices.setGravity(Gravity.CENTER);
            iconChoices.setPadding(0,0,0,dp(8));
            form.addView(iconChoices,new LinearLayout.LayoutParams(-1,-2));
            if(!BuildConfig.SHOW_SUPPORT||!AuthorSupport.OPENS_SITE)settingsLink(form,R.string.tapex_website,this::openWebsite);
            settingsLink(form,R.string.open_source_licenses,this::showLicenses);
            renderIcons();
            renderApp();
        }

        private void toggleIcons(){
            iconsOpen=!iconsOpen;
            renderIcons();
        }

        private void renderIcons(){
            iconToggle.setSelected(iconsOpen);
            iconChoices.setVisibility(iconsOpen?View.VISIBLE:View.GONE);
            if(!iconsOpen||iconChoices.getChildCount()!=0)return;
            LauncherIcon current=LauncherIcon.current(LibraryActivity.this);
            for(LauncherIcon icon:LauncherIcon.values()){
                ImageButton option=new ImageButton(LibraryActivity.this);
                option.setImageResource(icon.drawable);
                option.setScaleType(ImageView.ScaleType.FIT_CENTER);
                option.setContentDescription(getString(icon.label));
                option.setSelected(icon==current);
                option.setStateListAnimator(null);
                option.setBackgroundTintList(null);
                bindAppearance(option,a->{
                    StateListDrawable background=buttonBackground(option.isSelected()?a.control:Color.TRANSPARENT,a.pressed,12);
                    option.setBackground(background);
                    option.setPadding(dp(13),dp(13),dp(13),dp(13));
                });
                option.setOnClickListener(v->{
                    if(option.isSelected())return;
                    try{
                        if(usesLauncherAliasAsTaskRoot()){
                            // Android removes tasks rooted at a launcher alias when that alias is disabled.
                            startActivity(new Intent(LibraryActivity.this,LibraryIconSettingsActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                                .putExtra(CHANGE_LAUNCHER_ICON,icon.name())
                                .putExtra("launcher-settings-search",query.getText().toString())
                                .putExtra("launcher-settings-notes",notesOpen));
                            return;
                        }
                        icon.select(LibraryActivity.this);
                        for(int i=0;i<iconChoices.getChildCount();i++){
                            View child=iconChoices.getChildAt(i);
                            child.setSelected(child==option);
                            repaint(child);
                        }
                    }catch(RuntimeException failure){
                        Toast.makeText(LibraryActivity.this,R.string.launcher_icon_failed,Toast.LENGTH_SHORT).show();
                    }
                });
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,dp(66),1);
                size.setMargins(dp(2),0,dp(2),0);
                iconChoices.addView(option,size);
            }
        }

        void openWebsite(){
            openExternalPage("https://tapex-reader.ru/");
        }

        void openExternalPage(String url){
            try{
                startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
            }catch(ActivityNotFoundException|SecurityException unavailable){
                Toast.makeText(LibraryActivity.this,R.string.no_browser,Toast.LENGTH_SHORT).show();
            }
        }

        private void showLicenses(){
            openPage(R.string.open_source_licenses);
            settingsLink(form,R.string.privacy_policy,()->ThirdPartyLicenses.show(LibraryActivity.this,
                    new ThirdPartyLicenses.Entry(getString(R.string.privacy_policy),"privacy-"+getString(R.string.ui_language_tag)+".txt")));
            settingsLink(form,R.string.tapex_github,()->openExternalPage("https://github.com/Xelopat/tapex"));
            for(ThirdPartyLicenses.Entry entry:ThirdPartyLicenses.entries(LibraryActivity.this))
                settingsAction(form,entry.name,v->ThirdPartyLicenses.show(LibraryActivity.this,entry));
        }

        TextView detail(){
            TextView detail=label("",14,MUTED);
            themedText(detail,MUTED,Typeface.NORMAL);
            detail.setPadding(dp(12),dp(8),dp(12),dp(8));
            form.addView(detail);
            return detail;
        }

        private void renderApp(){
            boolean newer=websiteUpdates&&installedApp!=null&&release!=null&&release.code>installedVersionCode();
            String version=installedApp==null?"":installedApp.versionName;
            if(updateStatus==R.string.app_update_check_failed||updateStatus==R.string.app_update_no_browser||checking){
                status.setText(checking?R.string.checking_for_app_updates:updateStatus);
            }else if(newer){
                status.setText(getString(R.string.app_update_available,version,release.version));
            }else{
                status.setText(getString(updateStatus==R.string.app_up_to_date?R.string.app_up_to_date:R.string.app_version,version));
            }
            check.setVisibility(websiteUpdates&&installedApp!=null?View.VISIBLE:View.GONE);
            check.setEnabled(!checking);
            download.setVisibility(newer?View.VISIBLE:View.GONE);
            download.setEnabled(!checking);
            List<String> contents=newer?release.notes(getString(R.string.ui_language_tag)):Collections.emptyList();
            if(contents.isEmpty())contents=Arrays.asList(getResources().getStringArray(R.array.app_release_notes));
            whatsNew.setVisibility(contents.isEmpty()?View.GONE:View.VISIBLE);
            whatsNew.setSelected(notesOpen);
            notes.setVisibility(notesOpen&&!contents.isEmpty()?View.VISIBLE:View.GONE);
            notes.setText(TextUtils.join("\n\n",contents));
        }

        private void checkNow(){
            if(checking)return;
            checking=true;
            renderApp();
            AppUpdates.check(LibraryActivity.this).whenComplete((found,error)->runOnUiThread(()->{
                if(isFinishing()||isDestroyed()||!panel.isShowing())return;
                checking=false;
                updateStatus=error==null?R.string.app_up_to_date:R.string.app_update_check_failed;
                if(found!=null)release=found;
                if(page==R.string.library_app_settings)renderApp();
            }));
        }

        private void download(){
            if(release==null)return;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,release.downloadUri()).addCategory(Intent.CATEGORY_BROWSABLE));
            }catch(ActivityNotFoundException error){
                updateStatus=R.string.app_update_no_browser;
                renderApp();
            }
        }
    }

    private Button settingsLink(LinearLayout form,int text,Runnable action){
        Button row=new Button(this,null,android.R.attr.borderlessButtonStyle);
        row.setText(text);row.setAllCaps(false);row.setTextSize(16);
        row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        row.setMinHeight(dp(48));row.setStateListAnimator(null);row.setBackgroundTintList(null);
        bindAppearance(row,a->{
            row.setTypeface(a.typeface,Typeface.NORMAL);
            row.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
                new int[]{a.muted,a.ink}));
            row.setBackground(buttonBackground(Color.TRANSPARENT,a.pressed,8));
            row.setPaddingRelative(dp(12),dp(7),dp(12),dp(7));
        });
        row.setOnClickListener(v->action.run());
        form.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }
    private void settingsDivider(LinearLayout form){
        View divider=new View(this);
        bindAppearance(divider,a->divider.setBackgroundColor(a.line));
        LinearLayout.LayoutParams line=new LinearLayout.LayoutParams(-1,dp(1));
        line.setMargins(dp(12),dp(5),dp(12),dp(5));
        form.addView(divider,line);
    }

    private void readLibraryNotes(java.util.function.Consumer<List<LibraryNotes.Entry>> loaded){
        ReadingBackup.readNotes(getApplicationContext(),result->{
            if(isDestroyed()||isFinishing())return;
            try{
                Map<String,Book> books=new HashMap<>();
                for(Book b:sourceBooks.values())books.put(b.readerId(),bookEdits.apply(b));
                for(Book b:opened.values())books.putIfAbsent(b.readerId(),bookEdits.apply(b));
                List<LibraryNotes.Entry> notes=LibraryNotes.read(new JSONObject(result==null?"null":result),
                    books,getString(R.string.notes_unknown_book));
                loaded.accept(notes);
            }catch(JSONException failure){
                Toast.makeText(this,ReaderWeb.dataError(this,R.string.notes_load_failed),Toast.LENGTH_LONG).show();
            }
        });
    }

    private void showLibraryNotes(){
        hideKeyboard();
        query.clearFocus();
        LibraryNotes.show(this,this::readLibraryNotes,this::openLibraryNote,this::chooseNotesFile);
    }

    private void openLibraryNote(LibraryNotes.Entry note){
        Book b=note.book;
        if(b==null||!(b.isDocument()?canReadDocument(b):new File(b.location).isFile())){
            Toast.makeText(this,R.string.notes_book_unavailable,Toast.LENGTH_LONG).show();
            return;
        }
        try{open(b,true,false,note.target());}
        catch(JSONException failure){Toast.makeText(this,ReaderWeb.dataError(this,R.string.notes_load_failed),Toast.LENGTH_LONG).show();}
    }

    void openExample(JSONObject example,AlertDialog editor,AlertDialog collection,java.util.function.BooleanSupplier dirty){
        JSONObject source=example.optJSONObject("source");
        if(source==null)return;
        String hash=example.optString("sourceHash"),id=source.optString("reader");
        JSONObject position=source.optJSONObject("position");
        if(!hash.matches("[a-f0-9]{64}")||position==null||position.optString("cfi").isEmpty())return;
        Map<String,Book> candidates=new java.util.LinkedHashMap<>();
        for(Book b:sourceBooks.values())candidates.put(b.readerId(),b);
        for(Book b:opened.values())candidates.putIfAbsent(b.readerId(),b);
        JSONObject known=CatalogState.read(CloudSync.prefs(this),CatalogState.KNOWN);
        List<Book> matches=new ArrayList<>();
        if(candidates.containsKey(id))matches.add(candidates.get(id));
        for(Map.Entry<String,Book> entry:candidates.entrySet())
            if(!entry.getKey().equals(id)&&hash.equals(known.optString(entry.getKey())))matches.add(entry.getValue());
        int request=++openRequest;
        worker.execute(()->{
            Book found=null;
            for(Book book:matches)try{
                if(hash.equals(BookContent.hashForOpening(this,book,""))){found=book;break;}
            }catch(java.io.IOException|SecurityException ignored){}
            Book result=found;
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||openRequest!=request||!editor.isShowing())return;
                if(result==null){Toast.makeText(this,R.string.notes_book_unavailable,Toast.LENGTH_SHORT).show();return;}
                if(dirty.getAsBoolean()){Toast.makeText(this,R.string.example_save_first,Toast.LENGTH_SHORT).show();return;}
                collection.dismiss();
                editor.dismiss();
                open(result,true,false,source.toString());
            });
        });
    }

    private void chooseNotesFile(List<LibraryNotes.Entry> notes,boolean markdown){
        chooseTextFile("tapex-notes",markdown,()->LibraryNotes.exportText(notes,getString(R.string.library_notes),markdown,this));
    }

    void chooseTextFile(String filename,boolean markdown,java.util.function.Supplier<String> content){
        if(pendingNotesFile!=null)return;
        // Keep the exact selection across picker recreations without putting book text in a Bundle.
        String name="notes-"+UUID.randomUUID();
        File snapshot=new File(getCacheDir(),name);
        worker.execute(()->{
            try(java.io.OutputStream out=new java.io.FileOutputStream(snapshot)){
                String text=content.get();
                out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }catch(java.io.IOException failure){
                snapshot.delete();
                runOnUiThread(()->Toast.makeText(this,R.string.notes_export_failed,Toast.LENGTH_LONG).show());
                return;
            }
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||pendingNotesFile!=null){snapshot.delete();return;}
                pendingNotesFile=name;
                Intent selector=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(markdown?"text/markdown":"text/plain")
                    .putExtra(Intent.EXTRA_TITLE,filename+(markdown?".md":".txt"));
                try{startActivityForResult(selector,EXPORT_NOTES);}
                catch(ActivityNotFoundException failure){
                    exportNotes(null);
                    Toast.makeText(this,R.string.file_picker_unavailable,Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void exportNotes(Uri uri){
        if(pendingNotesFile==null)return;
        File snapshot=new File(getCacheDir(),pendingNotesFile);
        pendingNotesFile=null;
        if(uri==null){snapshot.delete();return;}
        worker.execute(()->{
            int feedback=R.string.notes_export_saved;
            try(java.io.InputStream input=new java.io.FileInputStream(snapshot);
                java.io.OutputStream target=getContentResolver().openOutputStream(uri,"wt")){
                if(target==null)throw new java.io.IOException();
                byte[] buffer=new byte[16384];
                for(int n;(n=input.read(buffer))!=-1;)target.write(buffer,0,n);
            }catch(java.io.IOException|SecurityException failure){feedback=R.string.notes_export_failed;}
            finally{snapshot.delete();}
            int message=feedback;
            runOnUiThread(()->{
                if(!isDestroyed()&&!isFinishing())Toast.makeText(this,message,Toast.LENGTH_LONG).show();
            });
        });
    }
    private void settingsSection(LinearLayout form,String name){
        TextView heading=label(name,13,GREEN);themedText(heading,GREEN,Typeface.BOLD);
        heading.setPadding(0,dp(12),0,dp(4));form.addView(heading);
    }
    private void libraryToggle(LinearLayout form,String title,boolean checked,java.util.function.Consumer<Boolean> change){
        Switch toggle=new Switch(this);toggle.setText(title);themedSwitch(toggle);toggle.setMinHeight(dp(48));
        toggle.setPadding(dp(12),dp(6),dp(10),dp(6));toggle.setTextSize(16);toggle.setSwitchPadding(dp(10));
        toggle.setChecked(checked);toggle.setOnCheckedChangeListener((view,value)->change.accept(value));
        form.addView(toggle,new LinearLayout.LayoutParams(-1,-2));
    }
    private Button settingsAction(LinearLayout form,String title,View.OnClickListener listener){
        Button control=button(title,false,listener);
        control.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        LinearLayout.LayoutParams row=new LinearLayout.LayoutParams(-1,dp(44));row.topMargin=dp(5);
        form.addView(control,row);
        return control;
    }
    private void archiveSelection(){archiveBooks(new LinkedHashSet<>(selection));}
    private void archiveBooks(Set<String> identities){
        boolean adding=!archiveScope;
        if(adding)shelves.archive.addAll(identities);else shelves.archive.removeAll(identities);
        shelves.save();selection.clear();filter();
        if(adding&&!getPreferences(0).getBoolean("archive-hint",false)){
            Toast.makeText(this,R.string.archived_hint,Toast.LENGTH_SHORT).show();
            getPreferences(0).edit().putBoolean("archive-hint",true).apply();
        }
    }
    private void chooseGroup(){chooseGroup(new LinkedHashSet<>(selection));}
    private void chooseGroup(Set<String> identities){
        List<String> groups=new ArrayList<>(shelves.groups.keySet());
        if(groups.isEmpty()){newGroup(identities,()->{});return;}
        CharSequence[] labels=new CharSequence[groups.size()];
        boolean[] checked=new boolean[groups.size()];
        boolean[] touched=new boolean[groups.size()];
        for(int i=0;i<groups.size();i++){
            String name=groups.get(i);
            Set<String> members=shelves.groups.get(name);
            int count=0;
            for(String id:identities)if(members.contains(id))count++;
            checked[i]=count==identities.size();
            labels[i]=count==0||checked[i]?name:getString(R.string.group_partial,name,count,identities.size());
        }
        Runnable update=()->{
            for(int i=0;i<groups.size();i++){
                if(!touched[i])continue;
                Set<String> members=shelves.groups.get(groups.get(i));
                if(checked[i])members.addAll(identities);
                else members.removeAll(identities);
            }
            shelves.groups.values().removeIf(Set::isEmpty);
        };
        AlertDialog choices=dialog().setTitle(R.string.groups)
            .setMultiChoiceItems(labels,checked,(d,i,value)->{checked[i]=value;touched[i]=true;})
            .setNeutralButton(R.string.new_group,null)
            .setNegativeButton(R.string.cancel,null)
            .setPositiveButton(R.string.save,(d,w)->{
                update.run();
                shelves.save();
                selection.clear();filter();
            }).show();
        choices.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->
            newGroup(identities,()->{choices.dismiss();update.run();}));
    }
    private void newGroup(Set<String> identities,Runnable beforeSave){
        EditText name=dialogInput(getString(R.string.group_name));
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(45)});
        AlertDialog dialog=dialog().setTitle(getString(R.string.new_group)).setView(name)
            .setNegativeButton(getString(R.string.cancel),null).setPositiveButton(getString(R.string.save),(d,w)->{
                beforeSave.run();
                shelves.addTo(name.getText().toString().trim(),identities);
                selection.clear();filter();
            }).create();
        dialog.show();
        validateInput(name,dialog,text->!text.trim().isEmpty());
    }
    private EditText dialogInput(String hint){
        EditText input=new EditText(this);input.setSingleLine();input.setHint(hint);
        input.setPadding(dp(20),dp(12),dp(20),dp(12));input.setMinHeight(dp(48));
        return input;
    }
    private void validateInput(EditText input,AlertDialog dialog,java.util.function.Predicate<String> accepted){
        Button action=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        action.setEnabled(accepted.test(input.getText().toString()));
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int n,int after){}
            public void onTextChanged(CharSequence s,int a,int before,int n){action.setEnabled(accepted.test(s.toString()));}
            public void afterTextChanged(Editable s){}
        });
    }
    private void chooseBookToEdit(){
        List<Book> books=new ArrayList<>();
        for(List<Book> copies:selectedRows().values())books.add(copies.get(0));
        if(books.isEmpty())return;
        if(books.size()==1){editBook(books.get(0));return;}
        List<String> titles=new ArrayList<>();
        titles.add(getString(R.string.edit_selected_series));
        for(Book book:books)titles.add(book.displayTitle());
        dialog().setTitle(getString(R.string.choose_book_to_edit))
            .setItems(titles.toArray(new String[0]),(dialog,i)->{
                if(i==0)editSeries(books);
                else editBook(books.get(i-1));
            }).setNegativeButton(getString(R.string.cancel),null).show();
    }
    private void editSeries(List<Book> books){
        Set<String> identities=new LinkedHashSet<>(selection);
        Book first=books.get(0);
        boolean same=books.stream().allMatch(book->book.seriesKey().equals(first.seriesKey()));
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22),dp(8),dp(22),dp(10));
        AutoCompleteTextView field=seriesField(form,same?first.series:"",same?first.seriesKey():"");
        AlertDialog dialog=dialog().setTitle(getString(R.string.series_for_selection))
            .setView(form).setNegativeButton(getString(R.string.cancel),null)
            .setNeutralButton(getString(R.string.clear_series),(d,w)->saveSeries(identities,"",""))
            .setPositiveButton(getString(R.string.save),(d,w)->{
                String series=field.getText().toString().trim(),key=selectedSeries(field,series);
                saveSeries(identities,series,key.isEmpty()?Book.seriesKey(series,first.author):key);
            }).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
        validateInput(field,dialog,text->!text.trim().isEmpty());
    }
    private void saveSeries(Set<String> identities,String series,String key){
        saveBookFiles(identities,null,null,series,0,key,null,false);
    }

    private void saveBookFiles(Set<String> identities,String title,String author,String series,double volume,
                                String key,Bitmap image,boolean artworkChanged){
        List<Book> targets=new ArrayList<>();
        for(String id:identities){
            Book book=sourceBooks.get(id);
            if(book!=null)targets.add(book);
        }
        if(targets.isEmpty())return;
        if(targets.size()>1){
            dialog().setTitle(R.string.edit_book).setMessage(getString(R.string.edit_multiple,targets.size()))
                .setPositiveButton(R.string.save,(d,w)->writeBooks(targets,title,author,series,volume,key,image,artworkChanged))
                .setNegativeButton(R.string.cancel,null).show();
        }else writeBooks(targets,title,author,series,volume,key,image,artworkChanged);
    }

    private void writeBooks(List<Book> targets,String title,String author,String series,double volume,
                             String key,Bitmap image,boolean artworkChanged){
        AlertDialog busy=dialog().setMessage(R.string.edit_writing).setCancelable(false).show();
        CatalogRules active=rules;
        worker.execute(()->{
            Map<String,Book> written=new HashMap<>();
            Set<String> failed=new LinkedHashSet<>();
            List<String> failedIds=new ArrayList<>();
            for(Book source:targets){
                if(Thread.currentThread().isInterrupted())break;
                try{
                    boolean groupOnly=title==null;
                    double index=groupOnly&&!series.isEmpty()?bookEdits.apply(source).volume:volume;
                    Bitmap art=image;
                    if(!groupOnly&&!artworkChanged&&BookCovers.hasCustom(this,source.readerId()))
                        art=BookCovers.load(this,source,active);
                    boolean seriesChanged=!series.equals(source.series)||index!=source.volume;
                    BookXml edit=new BookXml(groupOnly||title.equals(source.title)||source.title.isEmpty()&&title.equals(source.displayTitle())?null:title,
                        groupOnly||author.equals(source.author)?null:author,seriesChanged?series:null,index,art);
                    if(edit.title!=null||edit.author!=null||edit.series!=null||art!=null){
                        try(BookFileEditor.Draft draft=BookFileEditor.prepare(this,source,edit,active)){
                            CountDownLatch ready=new CountDownLatch(1);
                            boolean[] accepted={false};
                            main.post(()->ReadingBackup.prepareMetadataEdit(getApplicationContext(),draft,value->{
                                accepted[0]="true".equals(value);ready.countDown();
                            }));
                            if(!ready.await(20,TimeUnit.SECONDS)||!accepted[0])throw new java.io.IOException("No reading binding");
                            draft.commit();
                            CloudLibrary.edited(this,draft);
                            written.put(source.identity,draft.updated);
                        }
                    }
                    bookEdits.persisted(source.identity,key,groupOnly);
                    if(!groupOnly)BookCovers.setCustom(this,Collections.singletonList(source.readerId()),null);
                }catch(InterruptedException stopped){
                    Thread.currentThread().interrupt();break;
                }catch(Exception unsafe){
                    android.util.Log.w("TapexEdit","File edit skipped ("+source.type()+"): "+unsafe.getClass().getSimpleName());
                    failed.add(source.identity);failedIds.add(source.readerId());
                }
            }
            runOnUiThread(()->{
                if(isDestroyed())return;
                busy.dismiss();
                if(!written.isEmpty()){
                    List<Book> updated=new ArrayList<>(catalog.size());
                    for(Book source:catalog)updated.add(written.getOrDefault(source.identity,source));
                    catalog=updated;
                    opened.replaceAll((id,old)->written.containsKey(id)?written.get(id).withOpenedAt(old.openedAt):old);
                    saveOpened();
                    openedCopies=Collections.emptyMap();
                    refreshOpenedCopies();
                    worker.execute(()->{
                        try{BookIndex.save(this,updated);}
                        catch(java.io.IOException ignored){main.post(()->{if(!isDestroyed())scan(true);});}
                    });
                }
                finishBookEdit();
                if(!failed.isEmpty()){
                    dialog().setTitle(R.string.edit_cannot_write)
                        .setMessage(getString(R.string.edit_local_option,failed.size()))
                        .setNegativeButton(R.string.cancel,null)
                        .setPositiveButton(R.string.edit_local,(d,w)->{
                            if(title==null)bookEdits.saveSeries(failed,series,key);
                            else bookEdits.save(failed,title,author,series,volume,key);
                            if(artworkChanged)saveCover(failedIds,image);
                            finishBookEdit();
                        }).show();
                }
            });
        });
    }

    private void finishBookEdit(){
        ContinueWidget.refresh(this);
        covers.close();covers=new CoverLoader(this);
        selection.clear();filter();
    }
    private void editBook(Book book){
        List<Book> copies=new ArrayList<>();
        for(Book copy:selectedFiles())if(copy.identity.equals(book.identity)||
            !showCopies&&volumeKey(copy).equals(volumeKey(book)))copies.add(copy);
        editBook(book,copies);
    }
    private void editBook(Book book,List<Book> copies){
        if(copies.isEmpty())return;
        Set<String> identities=new LinkedHashSet<>();
        for(Book copy:copies)identities.add(copy.identity);
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22),dp(8),dp(22),dp(8));
        CoverEdit artwork=new CoverEdit(form,book,identities);
        EditText title=bookField(form,getString(R.string.book_title),book.displayTitle());
        EditText author=bookField(form,getString(R.string.author),book.author);
        AutoCompleteTextView series=seriesField(form,book.series,book.seriesKeyOverride);
        EditText volume=bookField(form,getString(R.string.volume_number_label),book.volume>0?java.math.BigDecimal.valueOf(book.volume).stripTrailingZeros().toPlainString():"");
        artwork.online.setOnClickListener(v->artwork.search(title,author,series,volume));
        volume.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        boolean writesFile=BookFileEditor.supported(book);
        if(!writesFile)form.addView(label(getString(R.string.edit_local_hint),13,MUTED));
        if(!archiveScope&&EditionSession.text(book)){
            List<Book> sources=new ArrayList<>();
            for(Book copy:copies)if(EditionSession.text(copy))sources.add(copy);
            settingsDivider(form);
            Button replace=settingsLink(form,R.string.edition_change,()->chooseEditionSource(sources));
            android.graphics.drawable.Drawable icon=getDrawable(R.drawable.library_transfer).mutate();
            icon.setBounds(0,0,dp(22),dp(22));
            replace.setCompoundDrawablesRelative(icon,null,null,null);
            replace.setCompoundDrawablePadding(dp(12));
            bindAppearance(replace,a->{
                icon.setTint(a.accent);
                replace.setTextColor(a.accent);
                replace.setPaddingRelative(dp(2),dp(7),dp(2),dp(7));
            });
        }
        ScrollView scroll=new ScrollView(this);
        scroll.addView(form);
        AlertDialog.Builder editor=dialog().setTitle(getString(R.string.edit_book)).setView(scroll)
            .setNegativeButton(R.string.cancel,null).setPositiveButton(writesFile?R.string.write_book:R.string.save,null);
        if(bookEdits.hasAny(identities))editor.setNeutralButton(getString(R.string.restore_book_metadata),(dialog,which)->{
            bookEdits.remove(identities);
            ContinueWidget.refresh(this);
            selection.clear();filter();
        });
        AlertDialog dialog=editor.create();
        coverEdit=artwork;
        dialog.setOnDismissListener(d->{
            artwork.stopSearch();
            if(coverEdit==artwork)coverEdit=null;
        });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
        String numberAtOpen=volume.getText().toString();
        artwork.editor=dialog;
        artwork.dirty=()->artwork.changed||!artwork.save.isEnabled()||!book.displayTitle().contentEquals(title.getText())
            ||!book.author.contentEquals(author.getText())||!book.series.contentEquals(series.getText())
            ||!book.seriesKeyOverride.equals(selectedSeries(series,series.getText().toString().trim()))
            ||!numberAtOpen.contentEquals(volume.getText());
        artwork.save=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        protectEdits(dialog,artwork.dirty,true);
        artwork.preview(null,false);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->{
            String name=title.getText().toString().trim(),seriesName=series.getText().toString().trim();
            if(name.isEmpty()){title.setError(getString(R.string.enter_title));return;}
            String number=volume.getText().toString().trim().replace(',','.');
            double value=0;
            if(seriesName.isEmpty()&&!number.isEmpty()&&book.series.isEmpty()){series.setError(getString(R.string.edit_volume_series));return;}
            if(!seriesName.isEmpty()&&!number.isEmpty()){
                try{value=Double.parseDouble(number);}
                catch(NumberFormatException e){volume.setError(getString(R.string.enter_volume_number));return;}
                if(!Double.isFinite(value)||value<0){volume.setError(getString(R.string.enter_volume_number));return;}
            }
            String writer=author.getText().toString().trim(),key=selectedSeries(series,seriesName);
            dialog.dismiss();
            saveBookFiles(identities,name,writer,seriesName,value,key,artwork.image,artwork.changed);
        });
    }

    private final class CoverEdit {
        final Book book;
        final List<String> ids=new ArrayList<>();
        final ImageView picture;
        final LibraryCoverTile.MiniCover placeholder;
        final Button reset,online;
        AlertDialog editor;
        java.util.function.BooleanSupplier dirty;
        Button save;
        int request;
        boolean changed;
        Bitmap image;

        CoverEdit(LinearLayout form,Book book,Set<String> identities){
            this.book=book;
            for(String id:identities){
                Book source=sourceBooks.get(id);
                if(source!=null)ids.add(source.readerId());
            }
            LinearLayout row=new LinearLayout(LibraryActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout thumb=new FrameLayout(LibraryActivity.this);
            placeholder=new LibraryCoverTile.MiniCover(LibraryActivity.this);
            thumb.addView(placeholder,new FrameLayout.LayoutParams(-1,-1));
            picture=new ImageView(LibraryActivity.this);
            picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            picture.setContentDescription(getString(R.string.cover_of,book.displayTitle()));
            thumb.addView(picture,new FrameLayout.LayoutParams(-1,-1));
            thumb.setOnClickListener(v->pickCover());
            row.addView(thumb,new LinearLayout.LayoutParams(dp(68),dp(98)));
            LinearLayout actions=new LinearLayout(LibraryActivity.this);
            actions.setOrientation(LinearLayout.VERTICAL);
            actions.setPadding(dp(12),0,0,0);
            settingsAction(actions,getString(R.string.pick_cover),v->pickCover());
            online=settingsAction(actions,getString(R.string.cover_online),null);
            reset=settingsAction(actions,getString(R.string.reset_cover),v->preview(null,true));
            reset.setVisibility(ids.stream().anyMatch(id->BookCovers.hasCustom(LibraryActivity.this,id))?View.VISIBLE:View.GONE);
            row.addView(actions,new LinearLayout.LayoutParams(0,-2,1));
            form.addView(row,new LinearLayout.LayoutParams(-1,-2));
        }

        AlertDialog picker;
        void stopSearch(){
            if(picker!=null)picker.dismiss();
        }

        void search(EditText title,EditText author,EditText series,EditText volume){
            String name=title.getText().toString().trim();
            if(name.isEmpty()){title.setError(getString(R.string.enter_title));return;}
            List<CatalogSearch.Source> sources=CoverSearch.sources(LibraryActivity.this);
            if(sources.isEmpty()){
                Toast.makeText(LibraryActivity.this,R.string.cover_sources_off,Toast.LENGTH_LONG).show();
                return;
            }
            LinearLayout body=new LinearLayout(LibraryActivity.this);
            body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(20),dp(6),dp(20),dp(4));
            LinearLayout line=new LinearLayout(LibraryActivity.this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            EditText field=dialogInput(getString(R.string.book_title));
            field.setSingleLine(true);field.setText(CoverSearch.clean(name));
            field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            line.addView(field,new LinearLayout.LayoutParams(0,dp(48),1));
            String writer=author.getText().toString().trim(),cycle=series.getText().toString().trim(),number=volume.getText().toString().trim();
            body.addView(line);
            ProgressBar busy=new ProgressBar(LibraryActivity.this,null,android.R.attr.progressBarStyleHorizontal);
            busy.setIndeterminate(true);
            body.addView(busy,new LinearLayout.LayoutParams(-1,dp(5)));
            ImageView preview=new ImageView(LibraryActivity.this);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            body.addView(preview,new LinearLayout.LayoutParams(-1,Math.min(dp(225),getResources().getDisplayMetrics().heightPixels/4)));
            TextView detail=label("",14,MUTED);detail.setGravity(Gravity.CENTER);detail.setMaxLines(3);
            detail.setPadding(0,dp(6),0,dp(6));body.addView(detail);
            HorizontalScrollView strip=new HorizontalScrollView(LibraryActivity.this);
            LinearLayout choices=new LinearLayout(LibraryActivity.this);strip.addView(choices);
            body.addView(strip);
            ScrollView scroll=new ScrollView(LibraryActivity.this);scroll.addView(body);
            AlertDialog window=dialog().setTitle(R.string.cover_results).setView(scroll)
                .setPositiveButton(R.string.cover_replace,null).setNegativeButton(R.string.cancel,null).create();
            picker=window;
            ExecutorService pool=Executors.newFixedThreadPool(2);
            class Results {
                final List<Future<?>> jobs=new ArrayList<>();
                final List<CoverSearch.Choice> items=new ArrayList<>();
                int generation,pending,problem;
                CoverSearch.Choice current;
                boolean selected;
                void cancel(){
                    generation++;
                    for(Future<?> job:jobs)job.cancel(true);
                    jobs.clear();
                }
                void show(CoverSearch.Choice item){
                    current=item;
                    preview.setImageBitmap(item.image);
                    preview.setContentDescription(item.title);
                    detail.setText(getString(R.string.two_lines,item.title,item.author.isEmpty()?item.source:getString(R.string.pair_dash,item.author,item.source)));
                    for(int i=0;i<choices.getChildCount();i++){
                        View option=choices.getChildAt(i);
                        option.setBackgroundColor(option.getTag()==item?appearance.accent:Color.TRANSPARENT);
                    }
                    window.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                }
                void add(CoverSearch.Choice item){
                    if(items.stream().anyMatch(old->old.digest.equals(item.digest)))return;
                    items.add(item);
                    items.sort(Comparator.comparingInt((CoverSearch.Choice c)->c.score).reversed());
                    if(items.size()>5)items.remove(items.get(5)==current?4:5);
                    choices.removeAllViews();
                    for(CoverSearch.Choice c:items){
                        ImageView option=new ImageView(LibraryActivity.this);
                        option.setTag(c);option.setImageBitmap(c.image);option.setContentDescription(c.title+" "+c.source);
                        option.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        option.setPadding(dp(2),dp(2),dp(2),dp(2));
                        option.setOnClickListener(v->{selected=true;show(c);});
                        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(dp(54),dp(78));size.setMarginEnd(dp(6));
                        choices.addView(option,size);
                    }
                    strip.setVisibility(items.size()>1?View.VISIBLE:View.GONE);
                    preview.setVisibility(View.VISIBLE);
                    show(selected?current:items.get(0));
                }
                void start(){
                    String q=field.getText().toString().trim();
                    if(q.isEmpty()){field.setError(getString(R.string.enter_title));return;}
                    cancel();items.clear();current=null;selected=false;problem=0;
                    int id=generation;
                    pending=sources.size();
                    getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(),0);
                    strip.setVisibility(View.GONE);preview.setVisibility(View.GONE);
                    busy.setVisibility(View.VISIBLE);detail.setText(R.string.cover_searching);
                    window.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    for(CatalogSearch.Source src:sources)jobs.add(pool.submit(()->{
                        int error=0;
                        try{
                            CoverSearch.find(src,q,writer,cycle,number,c->runOnUiThread(()->{
                                if(generation==id&&window.isShowing())add(c);
                            }));
                        }catch(Exception e){error=CatalogClient.reason(e);}
                        int failure=error;
                        runOnUiThread(()->{
                            if(generation!=id||!window.isShowing())return;
                            if(failure!=0)problem=failure==R.string.net_status?R.string.net_unavailable:failure;
                            if(--pending!=0)return;
                            busy.setVisibility(View.INVISIBLE);
                            if(items.isEmpty())detail.setText(problem==0?R.string.cover_missing:problem);
                        });
                    }));
                }
            }
            Results results=new Results();
            line.addView(button(getString(R.string.cover_lookup_confirm),false,v->results.start()));
            field.setOnEditorActionListener((v,action,event)->{
                if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;
                results.start();return true;
            });
            window.setOnDismissListener(d->{results.cancel();pool.shutdownNow();picker=null;});
            window.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            window.show();
            window.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(results.current==null||coverEdit!=this)return;
                ++request;changed=true;image=results.current.image;
                picture.setImageBitmap(image);placeholder.setVisibility(View.GONE);reset.setVisibility(View.VISIBLE);
                save.setEnabled(true);window.dismiss();
            });
            results.start();
        }

        void preview(Uri uri,boolean edit){
            int current=++request;
            save.setEnabled(!edit);
            worker.execute(()->{
                Bitmap result;
                try{
                    result=uri!=null?BookCovers.pickedImage(LibraryActivity.this,uri):
                        edit?BookCovers.original(LibraryActivity.this,book,rules):BookCovers.load(LibraryActivity.this,book,rules);
                }catch(java.io.IOException|RuntimeException invalid){
                    runOnUiThread(()->{
                        if(coverEdit!=this||request!=current)return;
                        save.setEnabled(true);
                        Toast.makeText(LibraryActivity.this,R.string.cover_failed,Toast.LENGTH_SHORT).show();
                    });
                    return;
                }
                runOnUiThread(()->{
                    if(isDestroyed()||coverEdit!=this||request!=current)return;
                    if(edit){
                        changed=true;
                        image=uri==null?null:result;
                        reset.setVisibility(image==null?View.GONE:View.VISIBLE);
                    }
                    picture.setImageBitmap(result);
                    placeholder.setVisibility(result==null?View.VISIBLE:View.GONE);
                    save.setEnabled(true);
                });
            });
        }
    }
    private EditText bookField(LinearLayout form,String title,String value){
        EditText field=dialogInput(title);
        configureBookField(field,title,value);
        addFieldLabel(form,title);
        form.addView(field,new LinearLayout.LayoutParams(-1,dp(42)));
        return field;
    }
    private void addFieldLabel(LinearLayout form,String title){
        TextView caption=label(title,13,MUTED);
        caption.setPadding(0,dp(5),0,0);
        form.addView(caption);
    }
    private void configureBookField(EditText field,String title,String value){
        field.setSingleLine(true);
        field.setPadding(dp(2),0,dp(2),0);
        field.setText(value);
        field.setContentDescription(title);
    }
    private static final class SeriesSuggestion{
        final String name,key,author;
        final Set<String> members=new HashSet<>();
        SeriesSuggestion(String name,String key,String author){this.name=name;this.key=key;this.author=author;}
        @Override public String toString(){return name;}
        String label(boolean ambiguous,String unknownAuthor){return ambiguous?name+" — "+(author.isEmpty()?unknownAuthor:author):name;}
    }
    private static String selectedSeries(AutoCompleteTextView field,String name){
        if(name.isEmpty())return "";
        Object tag=field.getTag();
        if(tag instanceof SeriesSuggestion){
            SeriesSuggestion suggestion=(SeriesSuggestion)tag;
            if(CatalogRules.normalize(name).equals(CatalogRules.normalize(suggestion.name)))return suggestion.key;
        }
        return "";
    }
    private AutoCompleteTextView seriesField(LinearLayout form,String value,String key){
        Map<String,SeriesSuggestion> distinct=new LinkedHashMap<>();
        for(Book source:sourceBooks.values()){
            Book book=bookEdits.apply(source);
            if(book.series.isEmpty()||!visibleSource(book))continue;
            SeriesSuggestion series=distinct.computeIfAbsent(book.seriesKey(),id->new SeriesSuggestion(book.series,id,book.author));
            series.members.add(book.fingerprint.isEmpty()?"file:"+book.identity:"hash:"+book.fingerprint);
        }
        List<SeriesSuggestion> suggested=new ArrayList<>(distinct.values());
        suggested.sort(Comparator.comparing((SeriesSuggestion series)->series.name,Collator.getInstance()).thenComparing(series->series.author));
        Map<String,Integer> names=new HashMap<>();
        for(SeriesSuggestion series:suggested)names.merge(CatalogRules.normalize(series.name),1,Integer::sum);
        ArrayAdapter<SeriesSuggestion> suggestions=new ArrayAdapter<SeriesSuggestion>(this,android.R.layout.simple_dropdown_item_1line,new ArrayList<>()){
            @Override public View getView(int position,View view,ViewGroup parent){
                TextView item=(TextView)super.getView(position,view,parent);
                SeriesSuggestion series=getItem(position);
                item.setText(series.label(names.get(CatalogRules.normalize(series.name))>1,getString(R.string.unknown_author)));
                item.setTypeface(appearance.typeface);item.setTextColor(appearance.ink);
                return item;
            }
        };
        @android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
        class SeriesInput extends AutoCompleteTextView{
            private boolean edited;
            private final Runnable tapped=()->{
                if(isAttachedToWindow()&&hasFocus())showSuggestions(edited?getText().toString():"");
            };
            SeriesInput(){super(LibraryActivity.this);}
            @Override public boolean enoughToFilter(){return true;}
            @Override protected void performFiltering(CharSequence text,int keyCode){
                edited=true;
                showSuggestions(text.toString());
            }
            void showOnTap(){
                removeCallbacks(tapped);
                postDelayed(tapped,280);
            }
            private void showSuggestions(String text){
                String query=CatalogRules.normalize(text);
                int minimum=query.isEmpty()?3:query.codePointCount(0,query.length())<3?2:1;
                List<SeriesSuggestion> matches=new ArrayList<>();
                for(SeriesSuggestion series:suggested)
                    if(series.members.size()>=minimum&&CatalogRules.normalize(series.name).contains(query))matches.add(series);
                suggestions.setNotifyOnChange(false);
                suggestions.clear();suggestions.addAll(matches);suggestions.notifyDataSetChanged();
                if(matches.isEmpty())dismissDropDown();
                else if(hasFocus()&&isAttachedToWindow())showDropDown();
            }
        }
        SeriesInput field=new SeriesInput();
        configureBookField(field,getString(R.string.series),value);
        field.setDropDownBackgroundDrawable(shape(appearance.paper,8));
        if(!key.isEmpty())field.setTag(new SeriesSuggestion(value,key,""));
        field.setHint(getString(R.string.series_name));
        field.setAdapter(suggestions);
        field.setOnClickListener(view->field.showOnTap());
        field.setOnFocusChangeListener((view,focused)->{if(focused)field.showOnTap();});
        field.setOnItemClickListener((parent,view,index,id)->field.setTag(suggestions.getItem(index)));
        addFieldLabel(form,getString(R.string.series));
        form.addView(field,new LinearLayout.LayoutParams(-1,dp(42)));
        return field;
    }
    private void showRemoteActions(CloudLibrary.Remote item){
        BookActions menu=new BookActions(item.displayTitle(),false);
        if(item.downloadable)menu.add(R.drawable.library_download,getString(R.string.cloud_get_book),()->download(item));
        else menu.add(R.drawable.library_info,getString(R.string.cloud_location),()->
            dialog().setTitle(item.displayTitle()).setMessage(R.string.catalog_only_hint)
                .setPositiveButton(android.R.string.ok,null).show());
        if(item.downloadable)menu.add(R.drawable.library_trash,getString(R.string.drive_remove_confirm),()->
            CloudStorage.removeDriveCopy(this,item.digest,item.displayTitle(),this::syncCatalog));
        menu.show();
    }

    private void syncCatalog(){
        CloudSyncJob.filesAdded(this);
        CloudSync.start(this,()->resumed&&!readerInFlight,null);
    }

    private void confirmDelete(){
        boolean grouped=selectedRows().size()<selection.size();
        confirmDelete(selectedFiles(),grouped);
    }
    private void confirmDelete(List<Book> items,boolean grouped){
        confirmDelete(items,grouped,null);
    }
    private void confirmDelete(List<Book> items,boolean grouped,String warning){
        if(items.isEmpty()||deleting||scanning)return;
        String copies=grouped?" "+getString(R.string.delete_includes_copies):"";
        AlertDialog dialog=dialog().setTitle(getString(R.string.delete_from_device))
            .setMessage(warning==null?getString(R.string.delete_files_confirmation,items.size(),copies):warning)
            .setNegativeButton(getString(R.string.cancel),null).setPositiveButton(getString(R.string.delete),(d,w)->deleteBooks(items)).create();
        dialog.show();
        if(getPreferences(0).getInt("confirmed-deletes",0)<GUIDED_DELETES)delayDeleteConfirmation(dialog);
    }
    private void delayDeleteConfirmation(AlertDialog dialog){
        Button confirm=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        confirm.setEnabled(false);
        confirm.setText(getString(R.string.delete_countdown,3));
        CountDownTimer timer=new CountDownTimer(3000,250){
            @Override public void onTick(long remaining){confirm.setText(getString(R.string.delete_countdown,(remaining+999)/1000));}
            @Override public void onFinish(){confirm.setText(getString(R.string.delete));confirm.setEnabled(true);}
        };
        dialog.setOnDismissListener(ignored->timer.cancel());
        timer.start();
    }
    private void deleteBooks(List<Book> items){
        deleting=true;filter();
        List<Book> indexedBooks=new ArrayList<>(catalog);
        Map<String,String> aliases=downloadPaths;
        worker.execute(()->{
            Set<String> removed=new HashSet<>();
            List<String> failed=new ArrayList<>();
            Set<String> absent=new HashSet<>();
            Set<String> failedIds=new HashSet<>();
            for(Book book:items){
                if(!book.isDocument()&&java.nio.file.Files.notExists(new File(book.location).toPath())){
                    absent.add(book.identity);
                    continue;
                }
                try{
                    if(deleteFile(book)){removed.add(book.identity);continue;}
                }catch(Exception ignored){}
                failed.add(book.displayTitle());
                failedIds.add(book.identity);
            }
            int deletedCount=removed.size();
            // The user explicitly requested removal, but the file was already gone.
            // Forget that row without issuing a cloud delete or deleting reading data.
            Set<String> discarded=new HashSet<>(absent);
            // Discard the other address from metadata only, never delete twice.
            for(String id:new ArrayList<>(removed))removed.add(aliases.getOrDefault(id,id));
            aliases.forEach((id,path)->{if(removed.contains(path))removed.add(id);});
            if(!removed.isEmpty()){
                SharedPreferences preferences=getPreferences(0);
                int confirmed=preferences.getInt("confirmed-deletes",0);
                if(confirmed<GUIDED_DELETES)preferences.edit().putInt("confirmed-deletes",confirmed+1).apply();
                bookEdits.remove(removed);
                readingStatus.remove(removed);
            }
            discarded.addAll(removed);
            indexedBooks.removeIf(b->discarded.contains(b.identity));
            boolean saved=true;
            try{BookIndex.save(this,indexedBooks);}catch(java.io.IOException e){saved=false;}
            boolean indexSaved=saved;
            runOnUiThread(()->{
                if(isDestroyed())return;
                catalog=indexedBooks;opened.keySet().removeAll(discarded);saveOpened();
                ContinueWidget.removed(this,discarded);
                refreshOpenedCopies();
                shelves.forget(removed);selection.clear();deleting=false;
                if(!removed.isEmpty())CloudSyncJob.filesAdded(this);
                filter();
                if(deletedCount==0&&failed.isEmpty()&&indexSaved)return;
                String message=getString(R.string.deleted_files_count,deletedCount);
                if(!failed.isEmpty())message+=". "+getString(R.string.failed_deletions_count,failed.size());
                if(!indexSaved)message+=". "+getString(R.string.index_refresh_next_scan);
                if(items.size()==1&&!failedIds.isEmpty()&&opened.containsKey(items.get(0).identity)
                        &&!isFinishing()&&indexedBooks.stream().noneMatch(b->failedIds.contains(b.identity))){
                    Book source=items.get(0);
                    dialog().setTitle(source.displayTitle()).setMessage(R.string.forget_unavailable_hint)
                        .setNegativeButton(R.string.cancel,null)
                        .setPositiveButton(R.string.forget_unavailable,(d,w)->{
                            opened.remove(source.identity);
                            saveOpened();
                            ContinueWidget.removed(this,failedIds);
                            refreshOpenedCopies();
                            filter();
                        }).show();
                }else Toast.makeText(this,message,Toast.LENGTH_LONG).show();
            });
        });
    }
    private boolean deleteFile(Book book) throws java.io.IOException{
        if(book.identity.startsWith("/")){
            java.nio.file.Path path=java.nio.file.Paths.get(book.identity);
            if(java.nio.file.Files.isRegularFile(path,java.nio.file.LinkOption.NOFOLLOW_LINKS)){
                java.nio.file.attribute.BasicFileAttributes current=java.nio.file.Files.readAttributes(path,
                    java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if(book.modified>=0&&book.modified!=current.lastModifiedTime().toMillis()||
                   book.size>=0&&book.size!=current.size())return false;
                try{java.nio.file.Files.delete(path);return true;}
                catch(java.io.IOException e){if(!book.isDocument())throw e;}
            }else if(!book.isDocument())return false;
        }
        return book.isDocument()&&DocumentsContract.deleteDocument(getContentResolver(),Uri.parse(book.location));
    }
    private void editRules(){editRules(rules);}

    private void editRules(CatalogRules draft){
        exclusions=new ExclusionEditor(draft);
        exclusions.show();
    }

    private final class ExclusionEditor {
        private final LinkedHashSet<String> formats;
        private final List<String> folders=new ArrayList<>();
        private final Button chooseFormats;
        private final LinearLayout folderRows;
        private final TextView folderCount;
        private final AlertDialog editor;

        ExclusionEditor(CatalogRules draft){
            formats=CatalogRules.extensionTokens(draft.extensions);
            for(String folder:draft.folders.split("\\R"))if(!CatalogRules.folderKey(folder).isEmpty())folders.add(folder.trim());
            LinearLayout form=new LinearLayout(LibraryActivity.this);
            form.setOrientation(LinearLayout.VERTICAL);
            form.setPadding(dp(20),dp(8),dp(20),dp(12));
            chooseFormats=settingsLink(form,R.string.excluded_formats,this::chooseFormats);
            bindAppearance(chooseFormats,a->{
                android.graphics.drawable.Drawable arrow=getDrawable(R.drawable.library_disclosure).mutate();
                arrow.setTint(a.muted);
                chooseFormats.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,arrow,null);
            });
            form.addView(label(getString(R.string.scan_format_help),13,MUTED));
            settingsDivider(form);
            folderCount=label("",13,GREEN);
            folderCount.setPadding(0,dp(12),0,dp(4));
            folderCount.setTypeface(folderCount.getTypeface(),Typeface.BOLD);
            form.addView(folderCount);
            folderRows=new LinearLayout(LibraryActivity.this);folderRows.setOrientation(LinearLayout.VERTICAL);
            settingsLink(form,R.string.choose_excluded_folder,this::pickFolder);
            form.addView(folderRows,-1,-2);
            settingsDivider(form);
            settingsLink(form,R.string.reset_exclusions,()->{
                formats.clear();
                formats.addAll(CatalogRules.extensionTokens(CatalogRules.DEFAULT_EXTENSIONS));
                folders.clear();
                for(String path:CatalogRules.DEFAULT_FOLDERS.split("\\R"))
                    if(!CatalogRules.folderKey(path).isEmpty())folders.add(path.trim());
                refresh();
            });
            ScrollView scroll=new ScrollView(LibraryActivity.this);scroll.addView(form);
            editor=dialog().setTitle(R.string.exclusions).setView(scroll)
                .setPositiveButton(R.string.save,(d,w)->applyRules(new CatalogRules(String.join(" ",formats),String.join("\n",folders))))
                .setNegativeButton(R.string.cancel,null).create();
            editor.setOnDismissListener(d->{if(exclusions==this)exclusions=null;});
            refresh();
        }

        void show(){editor.show();}

        private void refresh(){
            chooseFormats.setText(getString(R.string.choose_excluded_formats,formats.size()));
            folderCount.setText(folders.isEmpty()?getString(R.string.excluded_folders):
                getString(R.string.all_folder_count,folders.size()));
            folderRows.removeAllViews();
            folderRows.setPaddingRelative(dp(12),0,0,0);
            if(folders.isEmpty())folderRows.addView(label(getString(R.string.no_excluded_folders),13,MUTED));
            String root=Environment.getExternalStorageDirectory().getAbsolutePath()+"/";
            for(String folder:folders){
                LinearLayout row=new LinearLayout(LibraryActivity.this);row.setGravity(Gravity.CENTER_VERTICAL);
                String path=folder.startsWith(root)?folder.substring(root.length()):folder;
                TextView name=label(path,14,INK);
                name.setMinHeight(dp(44));name.setGravity(Gravity.CENTER_VERTICAL);
                name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                name.setTooltipText(folder);
                name.setOnClickListener(v->{
                    boolean expand=name.getMaxLines()==1;
                    name.setText(expand?folder:path);
                    name.setSingleLine(!expand);
                    name.setEllipsize(expand?null:TextUtils.TruncateAt.MIDDLE);
                });
                row.addView(name,new LinearLayout.LayoutParams(0,-2,1));
                ImageButton remove=iconButton(R.drawable.library_close,getString(R.string.remove_excluded_folder,folder),()->{
                    folders.remove(folder);refresh();
                });
                row.addView(remove,new LinearLayout.LayoutParams(dp(48),dp(48)));
                folderRows.addView(row,new LinearLayout.LayoutParams(-1,-2));
            }
        }

        private void chooseFormats(){
            TreeSet<String> options=new TreeSet<>(Book.FORMATS);options.addAll(formats);
            String[] types=options.toArray(new String[0]);
            String[] labels=new String[types.length];
            boolean[] excluded=new boolean[types.length];
            for(int i=0;i<types.length;i++){
                labels[i]=types[i].toUpperCase(Locale.ROOT);
                excluded[i]=formats.contains(types[i]);
            }
            dialog().setTitle(R.string.excluded_formats)
                .setMultiChoiceItems(labels,excluded,(d,index,checked)->excluded[index]=checked)
                .setPositiveButton(R.string.done,(d,w)->{saveFormats(types,excluded);refresh();})
                .setNeutralButton(R.string.enter_excluded_format,(d,w)->{saveFormats(types,excluded);refresh();enterFormat();})
                .setNegativeButton(R.string.cancel,null).show();
        }

        private void saveFormats(String[] types,boolean[] excluded){
            formats.clear();
            for(int i=0;i<types.length;i++)if(excluded[i])formats.add(types[i]);
        }

        private void enterFormat(){
            EditText field=dialogInput(getString(R.string.extension_exclusions_hint));
            dialog().setTitle(R.string.enter_excluded_format).setView(field)
                .setPositiveButton(R.string.add_exclusion,(d,w)->{formats.addAll(CatalogRules.extensionTokens(field.getText().toString()));refresh();})
                .setNegativeButton(R.string.cancel,null).show();
        }

        private void pickFolder(){
            Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            picker.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUri("com.android.externalstorage.documents","primary:"));
            try{startActivityForResult(picker,PICK_EXCLUDED_FOLDER);}
            catch(ActivityNotFoundException unavailable){Toast.makeText(LibraryActivity.this,R.string.file_picker_unavailable,Toast.LENGTH_SHORT).show();}
        }

        void addPickedFolder(Uri tree){
            String path=null;
            try{if(tree!=null)path=Book.storagePath(DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree)));}
            catch(IllegalArgumentException unavailable){}
            if(path==null){
                Toast.makeText(LibraryActivity.this,R.string.excluded_folder_unavailable,Toast.LENGTH_SHORT).show();
                return;
            }
            addFolder(path);
        }

        private void addFolder(String folder){
            String key=CatalogRules.folderKey(folder);
            if(!key.isEmpty()&&folders.stream().noneMatch(value->CatalogRules.folderKey(value).equals(key))){
                folders.add(folder);
                refresh();
            }
        }
    }
    private void applyRules(CatalogRules updated) {
        if(rules.sameExclusions(updated))return;
        rules=updated;rules.save(this);filter();
        if(scanDevice()||!bookFolders.folders().isEmpty())scan(false);
    }
    private void pickFile() {
        pickFile(PICK);
    }

    private boolean pickFile(int requestCode) {
        ++openRequest;
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION),requestCode);
            return true;
        }catch(ActivityNotFoundException failure){
            Toast.makeText(this,R.string.file_picker_unavailable,Toast.LENGTH_LONG).show();
            return false;
        }
    }
    private void pickBookFolder(){
        Intent selector=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try{startActivityForResult(selector,PICK_BOOK_FOLDER);}
        catch(ActivityNotFoundException failure){Toast.makeText(this,R.string.file_picker_unavailable,Toast.LENGTH_LONG).show();}
    }

    private void connectBookFolder(Uri tree){
        if(tree==null)return;
        worker.execute(()->{
            try{
                bookFolders.connect(tree);
                runOnUiThread(()->{if(!isDestroyed())scan(false);});
            }catch(SecurityException|IllegalArgumentException failure){
                runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,R.string.book_folder_connect_failed,Toast.LENGTH_LONG).show();});
            }
        });
    }

    private boolean hasAccess() {
        return Build.VERSION.SDK_INT>=30?Environment.isExternalStorageManager():
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;
    }
    private boolean scanDevice(){
        return hasAccess()&&getPreferences(0).getBoolean("scan-device",true);
    }
    private void setDeviceScan(boolean enabled){
        refreshCoverAccess();
        getPreferences(0).edit().putBoolean("scan-device",enabled).apply();
        scan(false);
    }

    private void refreshCoverAccess(){
        boolean granted=hasAccess();
        if(coversHadAccess==granted)return;
        // A missing thumbnail may be a cached read failure from before the grant.
        // Retire in-flight reads too, so they cannot refill the new cache.
        coversHadAccess=granted;
        covers.close();
        covers=new CoverLoader(this);
    }
    private void requestScan() {
        if(deleting)return;
        if(scanDevice()||!bookFolders.folders().isEmpty())startRequestedScan();
        else showSources();
    }
    private boolean announceRefresh;
    private String refreshFeedback;
    private final Runnable restoreSummary=()->{
        refreshFeedback=null;
        if(!isFinishing()&&!isDestroyed())paintSummary();
    };
    private String regularSummary="";
    private boolean summaryFilter;
    private void paintSummary(){
        String message=refreshFeedback==null?regularSummary:refreshFeedback;
        status.setText(message);
        boolean filter=summaryFilter&&refreshFeedback==null;
        android.graphics.drawable.Drawable arrow=filter?getDrawable(R.drawable.card_dropdown).mutate():null;
        if(arrow!=null){
            arrow.setTint(appearance.muted);
            arrow.setBounds(0,0,dp(17),dp(17));
        }
        status.setCompoundDrawablePadding(dp(4));
        status.setCompoundDrawablesRelative(null,null,arrow,null);
        status.setContentDescription(filter?getString(R.string.library)+", "+message:null);
    }
    private void startRequestedScan(){
        announceRefresh=true;
        if(scanning&&!scanProgress){
            // A passive scan in flight can still be using cached folder listings.
            rescanRequested=true;
            scanProgress=true;
            error="";
            filter();
        }else scan(false);
    }
    private void searchDevice(){
        if(scanDevice())startRequestedScan();
        else requestAllFilesScan();
    }
    private void requestAllFilesScan(){
        if(deleting)return;
        if(hasAccess()){setDeviceScan(true);return;}
        if(Build.VERSION.SDK_INT<30){requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},ACCESS);return;}
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20),dp(16),dp(20),dp(12));
        AlertDialog access=dialog().create();
        LinearLayout top=new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=label(getString(R.string.scan_find),19,INK);
        themedText(title,INK,Typeface.BOLD);
        top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        top.addView(iconButton(R.drawable.library_close,getString(R.string.cancel),access::dismiss),dp(48),dp(48));
        LinearLayout explanation=new LinearLayout(this);
        explanation.setOrientation(LinearLayout.VERTICAL);
        explanation.addView(top);
        TextView detail=label(getString(R.string.all_files_access_explanation),15,MUTED);
        detail.setPadding(0,dp(12),0,dp(18));
        ScrollView scroll=new ScrollView(this);
        explanation.addView(detail);
        scroll.addView(explanation);
        form.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        Button allow=button(getString(R.string.open_android_settings),true,v->{
            access.dismiss();
            try{startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName())),ACCESS);}
            catch(ActivityNotFoundException e){startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),ACCESS);}
        });
        allow.setMinHeight(dp(48));
        form.addView(allow,-1,-2);
        Button folder=button(getString(R.string.only_folder),false,v->{access.dismiss();pickBookFolder();});
        folder.setMinHeight(dp(48));
        bindAppearance(folder,a->folder.setBackground(buttonBackground(Color.TRANSPARENT,a.pressed,10)));
        form.addView(folder,-1,-2);
        access.setView(form);
        showBottomDialog(access);
    }
    private void schedulePassiveScan(long delay){
        if(!resumed||!catalogReady||(!scanDevice()&&bookFolders.folders().isEmpty()))return;
        main.removeCallbacks(passiveScan);
        main.postDelayed(passiveScan,delay);
    }
    private void refreshOnReturn(){
        if(scanning){entryScanPending=true;return;}
        schedulePassiveScan(0);
    }
    private void runPassiveScan(){
        if(!resumed||(!scanDevice()&&bookFolders.folders().isEmpty()))return;
        if(openingBook.getVisibility()==View.VISIBLE){schedulePassiveScan(1500);return;}
        if(scanning||deleting||selecting()){schedulePassiveScan(5000);return;}
        scan(true);
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        // Dialog gestures do not reach onUserInteraction. Never request an idle
        // refresh rate or animate the background while another window has focus.
        if(winter!=null)winter.resume(resumed&&focused);
    }
    @Override public void onUserInteraction(){
        super.onUserInteraction();
        if(winter!=null)winter.interaction();
    }
    @Override void onThemeClockChanged(){
        super.onThemeClockChanged();
        if(winter!=null)winter.refresh();
    }

    @Override protected void onResume(){
        super.onResume();
        if(!readerInFlight&&pendingNextVolume==null&&openingBook.getVisibility()!=View.VISIBLE)readingSession.enter(null);
        refreshCoverAccess();
        refreshAppearance();
        resumed=true;
        CloudSync.prefs(this).registerOnSharedPreferenceChangeListener(cloudChanged);
        if(CloudSync.prefs(this).contains(CloudSync.TYPE)||!cloudBooks.isEmpty()||!cloudCopies.isEmpty())refreshCloud();
        CloudSync.onLibrary(this,()->resumed&&!readerInFlight);
        winter.refresh();
        winter.resume(hasWindowFocus());
        refreshTransferredState();
        AppUpdates.preferences(this).registerOnSharedPreferenceChangeListener(updateChanged);
        syncUpdateBadge();
        readingStatus.listen(readingStatusChanged);
        if(openedOrderChanged)refreshOpenedOrder();
        else if(filterByProgress())filter();
        else if(adapter!=null)adapter.notifyDataSetChanged();
        if(scanDevice()){
            File downloads=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if(downloads.isDirectory()){
                downloadsObserver=new FileObserver(downloads.getAbsolutePath(),FileObserver.CLOSE_WRITE|FileObserver.MOVED_TO){
                    @Override public void onEvent(int event,String path){
                        if(path!=null&&Book.FORMATS.contains(Book.extension(path)))main.post(()->{
                            if(!resumed)return;
                            if(scanning)downloadsChanged=true;
                            else schedulePassiveScan(1500);
                        });
                    }
                };
                downloadsObserver.startWatching();
            }
        }
        refreshOnReturn();
    }
    @Override protected void onPause(){
        if(shelfNotice!=null)dismissNotice.run();
        resumed=false;
        winter.resume(false);
        AppUpdates.preferences(this).unregisterOnSharedPreferenceChangeListener(updateChanged);
        readingStatus.unlisten(readingStatusChanged);
        CloudSync.prefs(this).unregisterOnSharedPreferenceChangeListener(cloudChanged);
        main.removeCallbacks(refreshStatus);
        main.removeCallbacks(restoreSummary);
        if(refreshFeedback!=null)restoreSummary.run();
        main.removeCallbacks(passiveScan);
        if(downloadsObserver!=null){downloadsObserver.stopWatching();downloadsObserver=null;}
        super.onPause();
    }
    @Override protected void onStop(){
        if(textSearch!=null)textSearch.pause();
        super.onStop();
        refreshOpenedOrder();
    }
    private void refreshOpenedOrder(){
        if(!openedOrderChanged)return;
        openedOrderChanged=false;
        filter();
    }
    private void showScanReport(){
        String details=String.join("\n\n",scanReport.lines);
        if(scanReport.errors>scanReport.lines.size())
            details+="\n\n"+getResources().getQuantityString(R.plurals.scan_extra,scanReport.errors-scanReport.lines.size(),scanReport.errors-scanReport.lines.size());
        dialog().setTitle(R.string.scan_report).setMessage(details)
            .setPositiveButton(R.string.done,null).show();
    }
    private void chooseInitialFormats(){
        if(firstFormats!=null||isFinishing()||isDestroyed())return;
        Set<String> ordered=new LinkedHashSet<>(Arrays.asList("fb2","epub","pdf","txt","cbz","cbr","djvu","mobi","docx"));
        ordered.addAll(new TreeSet<>(Book.FORMATS));
        String[] extensions=ordered.toArray(new String[0]);
        String[] labels=new String[extensions.length];
        boolean[] chosen=new boolean[extensions.length];
        Set<String> excluded=CatalogRules.extensionTokens(rules.extensions);
        for(int i=0;i<extensions.length;i++){
            labels[i]=extensions[i].toUpperCase(Locale.ROOT);
            chosen[i]=!excluded.contains(extensions[i]);
        }
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18),dp(12),dp(18),dp(8));
        TextView title=label(getString(R.string.first_formats),18,INK);
        themedText(title,INK,Typeface.BOLD);
        title.setPadding(0,0,0,dp(8));
        ScrollView scroll=new ScrollView(this);
        LinearLayout options=new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(options);
        // Keep the actions visible even when Android would stack the stock dialog buttons.
        boolean shortWindow=getResources().getConfiguration().screenHeightDp<430;
        if(shortWindow)options.addView(title);else form.addView(title);
        form.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        Button find=button(getString(R.string.find_books),true,v->{
            for(int i=0;i<extensions.length;i++){
                if(chosen[i])excluded.remove(extensions[i]);
                else excluded.add(extensions[i]);
            }
            rules=new CatalogRules(String.join(" ",excluded),rules.folders);
            rules.save(this);
            firstFormats.dismiss();
            startFirstScan();
        });
        android.widget.CheckBox[] boxes=new android.widget.CheckBox[extensions.length];
        for(int i=0;i<extensions.length;i++){
            int index=i;
            android.widget.CheckBox box=boxes[i]=new android.widget.CheckBox(this);
            box.setText(labels[i]);
            box.setTextSize(16);
            box.setPaddingRelative(dp(8),0,0,0);
            box.setMinHeight(dp(48));
            themedText(box,INK,Typeface.NORMAL);
            bindAppearance(box,a->box.setButtonTintList(ColorStateList.valueOf(a.accent)));
            box.setChecked(chosen[i]);
            box.setOnCheckedChangeListener((v,checked)->{
                chosen[index]=checked;
                boolean any=false;
                for(boolean on:chosen)any|=on;
                find.setEnabled(any);
            });
            options.addView(box,-1,-2);
        }
        find.setEnabled(!excluded.containsAll(ordered));
        Button reset=button(getString(R.string.first_formats_skip),false,v->{
            Set<String> defaults=CatalogRules.extensionTokens(CatalogRules.DEFAULT_EXTENSIONS);
            for(int i=0;i<extensions.length;i++)boxes[i].setChecked(!defaults.contains(extensions[i]));
            scroll.smoothScrollTo(0,0);
        });
        bindAppearance(reset,a->reset.setBackground(buttonBackground(Color.TRANSPARENT,a.pressed,10)));
        for(Button action:new Button[]{find,reset}){
            action.setMinHeight(dp(48));
            form.addView(action,-1,-2);
        }
        firstFormats=dialog().setView(form).setOnCancelListener(d->startFirstScan()).create();
        showBottomDialog(firstFormats);
        Window window=firstFormats.getWindow();
        int height=dp(Math.min(660,Math.round(getResources().getConfiguration().screenHeightDp*.84f)));
        window.setLayout(window.getAttributes().width,height);
    }

    private void startFirstScan(){
        firstFormats=null;
        getPreferences(0).edit().putBoolean("initial-formats-chosen",true).apply();
        scan(false);
    }

    private void scan(boolean passive) {
        if(!catalogReady||scanning||deleting){
            if(!passive)rescanRequested=true;
            return;
        }
        main.removeCallbacks(passiveScan);
        if(!indexed&&!getPreferences(0).getBoolean("initial-formats-chosen",false)
                &&(scanDevice()||!bookFolders.folders().isEmpty())){
            chooseInitialFormats();
            return;
        }
        scanning=true;scanProgress=!passive;downloadsChanged=false;
        if(!passive){error="";filter();}
        CatalogRules activeRules=rules;
        List<Book> previous=catalog;
        boolean wasIndexed=indexed;
        boolean allFiles=scanDevice();
        List<Uri> trees=new ArrayList<>(bookFolders.folders().keySet());
        SharedPreferences preferences=getPreferences(0);
        // An explicit refresh must also detect stale directory listings on FUSE.
        boolean reuseListings=!announceRefresh;
        List<Book> scanOpened=new ArrayList<>(opened.values());
        boolean refreshMetadata=preferences.getInt("catalog-revision",0)<CATALOG_REVISION;
        boolean refreshArchives=!activeRules.extensions.equals(preferences.getString("indexed-archive-extensions",null));
        worker.execute(()->{
            try {
                BookIndex.Scan result=BookIndex.scan(this,activeRules,previous,wasIndexed,allFiles,trees,refreshMetadata,refreshArchives,reuseListings);
                List<Book> books=result.books;
                Map<String,String> paths=BookIndex.downloadPaths(this,scanOpened);
                boolean changed=!wasIndexed||!books.equals(previous)||refreshMetadata;
                if(changed)BookIndex.save(this,books);
                if(changed&&CloudSyncJob.hasNewFiles(this,previous,books))CloudSyncJob.filesAdded(this);
                Set<Uri> grants=BookTreeSources.readGrants(getContentResolver());
                Set<String> present=new HashSet<>();
                for(Book book:books)present.add(book.identity);
                int missing=0;
                if(changed)for(Book book:previous)if(!present.contains(book.identity))missing++;
                int dropped=missing,added=changed?present.size()-previous.size()+missing:0;
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    boolean aliasesChanged=!downloadPaths.equals(paths);
                    catalog=books;downloadPaths=paths;indexed=true;
                    boolean removed=opened.values().removeIf(b->b.isDocument()?
                        !BookTreeSources.canRead(grants,Uri.parse(b.location))||
                            DocumentsContract.isTreeUri(Uri.parse(b.location))&&!present.contains(b.identity):
                        allFiles&&!new File(b.identity).isFile());
                    if(removed)saveOpened();
                    if(changed||removed||aliasesChanged)refreshOpenedCopies();
                    if(changed||refreshArchives)preferences.edit().putBoolean("indexed",true).putInt("catalog-revision",CATALOG_REVISION)
                        .putString("indexed-archive-extensions",activeRules.extensions).apply();
                    boolean reportChanged=scanReport.errors!=result.report.errors;
                    scanReport=result.report;
                    boolean feedback=announceRefresh&&!rescanRequested&&resumed;
                    finishScan("",changed||removed||aliasesChanged||reportChanged||!error.isEmpty());
                    if(feedback){
                        int errors=scanReport.errors;
                        refreshFeedback=added>0&&dropped>0?getString(R.string.refresh_delta,added,dropped):
                            added>0?getString(R.string.refresh_added,added):
                            dropped>0?getString(R.string.refresh_dropped,dropped):
                            getString(changed?R.string.refresh_changed:R.string.refresh_same);
                        if(errors>0)refreshFeedback+="\n"+getString(R.string.refresh_errors,errors);
                        main.removeCallbacks(restoreSummary);
                        paintSummary();
                        main.postDelayed(restoreSummary,errors>0?5500:3000);
                    }
                });
            } catch(Exception e){runOnUiThread(()->finishScan(scanProgress?getString(R.string.scan_failed):"",false));}
        });
    }
    private void finishScan(String message,boolean changed){
        if(isDestroyed())return;
        scanning=false;
        if(!rescanRequested)announceRefresh=false;
        if(browsingFolders()){
            folderIndex=new LibraryFolders(this,bookFolders,scanDevice());
            updateScopeHeader();
            changed=true;
        }
        if(scanProgress||changed){scanProgress=false;error=message;filter();}
        long delay=entryScanPending?0:downloadsChanged?1500:PASSIVE_SCAN_INTERVAL;
        entryScanPending=false;
        if(rescanRequested){rescanRequested=false;scan(false);}
        else schedulePassiveScan(delay);
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] result){super.onRequestPermissionsResult(code,p,result);if(code==ACCESS && hasAccess()) setDeviceScan(true);}
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==PICK_EDITION){
            Book source=editionSource;
            editionSource=null;
            if(source!=null&&result==RESULT_OK&&data!=null)accept(data,source,true);
            return;
        }
        if(code==PICK_COVER){
            if(coverEdit!=null&&result==RESULT_OK&&data!=null&&data.getData()!=null&&"content".equals(data.getData().getScheme()))
                coverEdit.preview(data.getData(),true);
            return;
        }
        if(code==TRANSFER && result==RESULT_OK)refreshTransferredState();
        if(code==READ_BOOK){
            readerInFlight=false;
            CloudSync.bookClosed();
            if(result!=ReaderActivity.RECENT_BOOK_RESULT && result!=ReaderActivity.NEXT_VOLUME_RESULT)
                main.postDelayed(()->{
                    if(resumed&&!readerInFlight&&pendingNextVolume==null&&!isFinishing()&&!isDestroyed()
                            &&hasWindowFocus()&&openingBook.getVisibility()!=View.VISIBLE)
                        FeedbackSchedule.offer(this);
                },650);
            hideOpeningBook();
            readingSession.enter(null);
        }
        if(code==ACCESS && hasAccess()) setDeviceScan(true);
        if(code==PICK && result==RESULT_OK && data!=null) accept(data);
        if(code==PICK_REPLACEMENT){
            pickingReplacement=false;
            if(missingReading!=null){
                if(result==RESULT_OK&&data!=null)accept(data,missingReading);
                else offerReadingRecovery();
            }
        }
        if(code==PICK_EXCLUDED_FOLDER&&result==RESULT_OK&&data!=null&&exclusions!=null)exclusions.addPickedFolder(data.getData());
        if(code==PICK_BOOK_FOLDER&&result==RESULT_OK&&data!=null)connectBookFolder(data.getData());
        if(code==EXPORT_NOTES)exportNotes(result==RESULT_OK&&data!=null?data.getData():null);
        if(code==READ_BOOK&&result==ReaderActivity.RECENT_BOOK_RESULT&&data!=null){
            Book recent=opened.get(data.getStringExtra(ReaderActivity.RECENT_BOOK_ID));
            if(recent!=null)resumeBook(recent.withOpenedAt(System.currentTimeMillis()),BookTreeSources.readGrants(getContentResolver()));
            else Toast.makeText(this,R.string.book_file_unavailable,Toast.LENGTH_SHORT).show();
        }
        if(code==READ_BOOK&&result==ReaderActivity.NEXT_VOLUME_RESULT&&data!=null){
            String identity=data.getStringExtra(ReaderActivity.NEXT_VOLUME_ID);
            if(catalogReady)openNextVolume(identity);
            else pendingNextVolume=identity;
        }
    }
    private void openNextVolume(String identity){
        Book next=sourceBooks.get(identity);
        if(next!=null&&(next.isDocument()||new File(next.location).isFile()))open(next.withOpenedAt(System.currentTimeMillis()),true,true);
        else Toast.makeText(this,getString(R.string.next_volume_unavailable),Toast.LENGTH_SHORT).show();
    }
    private void accept(Intent data) {
        accept(data,null);
    }

    private void accept(Intent data,Book previous) {
        accept(data,previous,false);
    }

    private void accept(Intent data,Book previous,boolean edition) {
        ++openRequest;
        hideOpeningBook();
        Uri uri=data.getData();
        if(uri==null||(!"content".equals(uri.getScheme())&&!"file".equals(uri.getScheme()))){
            if(previous!=null&&!edition)offerReadingRecovery();
            return;
        }
        Book book=Book.selected(this,uri,data.getType());
        if(book==null||!Book.FORMATS.contains(Book.extension(book.name))){
            Toast.makeText(this,getString(R.string.unsupported_format),Toast.LENGTH_LONG).show();
            if(previous!=null&&!edition)offerReadingRecovery();
            return;
        }
        boolean persisted=!book.isDocument();
        if(book.isDocument()){
            int permissions=(data.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0?
                Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION:
                Intent.FLAG_GRANT_READ_URI_PERMISSION;
            try {getContentResolver().takePersistableUriPermission(uri,permissions);persisted=true;}
            catch(SecurityException ignored){persisted=canReadDocument(book);}
        }
        accept(book,persisted,previous,edition);
    }

    private void accept(Book book,boolean canReopen,Book previous){
        accept(book,canReopen,previous,false);
    }
    private void accept(Book book,boolean canReopen,Book previous,boolean edition){
        openingBook.setVisibility(View.VISIBLE);
        Book existing=sourceBooks.get(book.identity);
        long added=existing==null?System.currentTimeMillis():existing.recentDate();
        int request=++openRequest;
        CatalogRules activeRules=rules;
        List<Book> recent=new ArrayList<>(opened.values());
        worker.execute(()->{
            Book download=BookImport.downloadedFile(this,book);
            if(download!=null){
                // If this title was first read through the picker before access
                // was granted, switching to the path would give it a new readerId.
                for(Book prior:recent){
                    if(prior.identity.equals(download.identity))break;
                    if(!prior.isDocument()||!prior.name.equals(download.name))continue;
                    Book previousFile=BookImport.downloadedFile(this,prior);
                    if(previousFile!=null&&previousFile.identity.equals(download.identity)&&canReadDocument(prior)){
                        download=prior;
                        break;
                    }
                }
            }
            Book source=download==null?book:download;
            if(download==null&&!canReopen){
                try{source=BookImport.keep(this,book);}
                catch(java.io.IOException|RuntimeException ignored){}
            }
            boolean remember=canReopen||download!=null||!source.isDocument();
            BookDiscovery discovery=new BookDiscovery(this);
            Book metadata=BookMetadata.read(this,source,activeRules);
            if(BookImport.isCatalogCopy(this,source))metadata=source.withIndexMetadata(metadata);
            Book enriched=discovery.record(metadata,added);
            discovery.save();
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||request!=openRequest)return;
                if(edition){
                    hideOpeningBook();
                    if(!remember){editionError();return;}
                    reviewEdition(previous,bookEdits.apply(sourceBooks.getOrDefault(enriched.identity,enriched)));
                }else if(previous==null)open(enriched,remember);
                else if(missingShortcut!=null){
                    if(!remember)replacementFailed();
                    else checkShortcut(missingShortcut,previous,Collections.singletonList(enriched),true);
                }else checkReplacement(previous,enriched,remember,request);
            });
        });
    }
    private void restoreReadingSession(Set<Uri> readableUris){
        Book recent=opened.isEmpty()?null:opened.values().iterator().next();
        Book previous=readingSession.resumeFrom(recent);
        if(previous!=null)resumeBook(previous,readableUris);
    }

    private void resumeBook(Book previous,Set<Uri> readableUris){
        resumeBook(previous,readableUris,true);
    }

    private void resumeBook(Book previous,Set<Uri> readableUris,boolean offerRecovery){
        openingBook.setVisibility(View.VISIBLE);
        int request=++openRequest;
        worker.execute(()->{
            boolean available=canResume(previous,readableUris);
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||request!=openRequest)return;
                if(available)open(previous,true,true);
                else if(!offerRecovery){
                    hideOpeningBook();
                    readingSession.enter(null);
                    Toast.makeText(this,R.string.book_file_unavailable,Toast.LENGTH_SHORT).show();
                }
                else {
                    hideOpeningBook();
                    missingReading=previous;
                    offerReadingRecovery();
                }
            });
        });
    }

    private boolean canResume(Book book,Set<Uri> readableUris){
        if(!book.isDocument()){
            File file=new File(book.location);
            return file.isFile()&&file.canRead();
        }
        if(!BookTreeSources.canRead(readableUris,Uri.parse(book.location)))return false;
        try(java.io.InputStream stream=BookMetadata.open(this,book)){return true;}
        catch(java.io.IOException|SecurityException ignored){return false;}
    }

    private void offerReadingRecovery(){
        Book previous=missingReading;
        if(previous==null)return;
        dialog().setTitle(bookEdits.apply(previous).displayTitle()).setMessage(missingShortcut==null?R.string.last_book_unavailable:R.string.shortcut_missing)
            .setPositiveButton(R.string.choose_book_again,(d,w)->{
                pickingReplacement=pickFile(PICK_REPLACEMENT);
                if(!pickingReplacement)finishReadingRecovery();
            })
            .setNegativeButton(R.string.back_to_library,(d,w)->finishReadingRecovery())
            .setOnCancelListener(d->finishReadingRecovery()).show();
    }

    private void finishReadingRecovery(){
        if(missingReading!=null&&missingShortcut==null)readingSession.leave(missingReading.location);
        missingShortcut=null;
        missingReading=null;
        hideOpeningBook();
    }

    private void checkReplacement(Book previous,Book replacement,boolean remember,int request){
        String oldType=Book.extension(previous.name);
        String newType=Book.extension(replacement.name);
        if(!remember||!oldType.equals(newType)){
            replacementFailed();
            return;
        }
        ReadingBackup.readBinding(getApplicationContext(),previous.readerId(),result->{
            if(isDestroyed()||isFinishing()||request!=openRequest)return;
            try{
                JSONObject binding=new JSONObject(result==null?"null":result);
                String entry=binding.getString("entry");
                String expected=binding.getString("digest");
                worker.execute(()->{
                    String digest="";
                    try{
                        if("rar".equals(newType)&&!entry.isEmpty())BookContent.hash(this,replacement,"");
                        else digest=BookContent.hashForOpening(this,replacement,entry);
                    }catch(java.io.IOException|SecurityException failure){
                        runOnUiThread(()->{
                            if(!isDestroyed()&&!isFinishing()&&request==openRequest)replacementFailed();
                        });
                        return;
                    }
                    String actual=digest;
                    runOnUiThread(()->{
                        if(isDestroyed()||isFinishing()||request!=openRequest)return;
                        if(!expected.isEmpty()&&expected.equals(actual)){
                            recoverReading(previous,replacement,entry,actual,true,request);
                            return;
                        }
                        hideOpeningBook();
                        boolean unknown=expected.isEmpty()||actual.isEmpty();
                        dialog().setTitle(bookEdits.apply(replacement).displayTitle())
                            .setMessage(unknown?R.string.replacement_unverified:R.string.replacement_different)
                            .setPositiveButton(unknown?R.string.replacement_same_edition:R.string.replacement_keep_notes,
                                (d,w)->recoverReading(previous,replacement,entry,actual,unknown,request))
                            .setNegativeButton(android.R.string.cancel,(d,w)->offerReadingRecovery())
                            .setOnCancelListener(d->offerReadingRecovery()).show();
                    });
                });
            }catch(JSONException failure){replacementFailed();}
        });
    }

    private void recoverReading(Book previous,Book replacement,String entry,String digest,boolean exact,int request){
        openingBook.setVisibility(View.VISIBLE);
        ReadingBackup.relink(getApplicationContext(),previous.readerId(),replacement.readerId(),entry,digest,exact,result->{
            if(isDestroyed()||isFinishing()||request!=openRequest)return;
            if(!"true".equals(result)){replacementFailed();return;}
            if(exact){
                readingStatus.copyStatus(previous.identity,replacement.identity);
                if(!previous.identity.equals(replacement.identity))opened.remove(previous.identity);
            }else if(previous.identity.equals(replacement.identity))readingStatus.remove(Collections.singleton(previous.identity));
            if(missingShortcut!=null){
                shelves.relink(previous.identity,replacement.identity);
                BookShortcuts.remember(this,missingShortcut,replacement);
            }
            missingShortcut=null;missingReading=null;
            open(replacement.withOpenedAt(System.currentTimeMillis()),true,true);
        });
    }

    private void replacementFailed(){
        hideOpeningBook();
        Toast.makeText(this,R.string.replacement_unavailable,Toast.LENGTH_LONG).show();
        offerReadingRecovery();
    }
    private void openTransfer(ArrayList<String> selection){
        Intent intent=new Intent(this,LibraryTransferActivity.class);
        if(selection!=null)intent.putStringArrayListExtra(LibraryTransferActivity.BOOKS,selection);
        startActivityForResult(intent,TRANSFER);
    }

    private void addTransferredBooks(List<Book> books){
        Set<String> seen=new HashSet<>();
        for(Book book:books)seen.add(book.identity);
        for(Book book:LibraryTransfer.storedBooks(this))if(seen.add(book.identity))books.add(book);
    }

    private void refreshTransferredState(){
        long revision=LibraryTransfer.revision(this);
        SharedPreferences sync=CloudSync.prefs(this);
        Set<String> removed=sync.getStringSet(CatalogState.REMOVED,Collections.emptySet());
        if(revision==transferRevision&&removed.isEmpty())return;
        if(!removed.isEmpty()){
            if(opened.values().removeIf(b->removed.contains(CloudLibrary.stamp(b))))saveOpened();
            if(catalogReady){
                catalog=new ArrayList<>(catalog);
                catalog.removeIf(b->removed.contains(CloudLibrary.stamp(b)));
                sync.edit().remove(CatalogState.REMOVED).apply();
            }
            if(scanning)rescanRequested=true;
        }
        transferRevision=revision;
        ContinueWidget.refresh(this);
        shelves=new LibraryShelves(this);
        List<Book> updated=new ArrayList<>(catalog);
        addTransferredBooks(updated);
        catalog=updated;
        refreshOpenedCopies();
        filter();
        scan(true);
    }

    private void open(Book b) {open(sourceBooks.getOrDefault(b.identity,b),true);}
    private void open(Book b,boolean remember) {open(b,remember,false);}
    private void open(Book source,boolean remember,boolean resume) {
        open(source,remember,resume,null);
    }
    private void open(Book source,boolean remember,boolean resume,String note) {
        if(!LibraryTransfer.hasPending(this)){
            startBook(source,remember,resume,note);
            return;
        }
        int request=++openRequest;
        worker.execute(()->{
            List<LibraryTransfer.Pending> pending;
            try{pending=LibraryTransfer.pendingMatches(this,source);}
            catch(Exception unavailable){pending=Collections.emptyList();}
            List<LibraryTransfer.Pending> matches=pending;
            runOnUiThread(()->restorePending(source,matches,0,request,()->startBook(source,remember,resume,note)));
        });
    }

    private void restorePending(Book book,List<LibraryTransfer.Pending> matches,int index,int request,Runnable done){
        if(isDestroyed()||isFinishing()||openRequest!=request)return;
        if(index==matches.size()){done.run();return;}
        LibraryTransfer.Pending pending=matches.get(index);
        JSONObject records=new JSONObject(),verified=new JSONObject();
        try{
            if(LibraryTransfer.has(pending.chosen,LibraryTransfer.READING))
                pending.item.addRecords(records,verified,new LibraryTransfer.Match(book,""));
        }catch(JSONException invalid){done.run();return;}
        Runnable finish=()->{
            if(isDestroyed()||isFinishing()||openRequest!=request)return;
            try{
                pending.apply(this,book);
                shelves=new LibraryShelves(this);
            }catch(JSONException ignored){}
            restorePending(book,matches,index+1,request,done);
        };
        if(records.length()==0)finish.run();
        else ReadingBackup.importState(getApplicationContext(),records,verified,pending.preferLocal,count->{
            if(isDestroyed()||isFinishing()||openRequest!=request)return;
            if(count!=null)finish.run();else done.run();
        });
    }

    private void startBook(Book source,boolean remember,boolean resume,String note) {
        ++openRequest;
        if(remember&&!resume)source=source.withOpenedAt(System.currentTimeMillis());
        if(remember)readingSession.enter(source);
        if(remember){
            LinkedHashMap<String,Book> prior=new LinkedHashMap<>(opened);
            Book priorBook=prior.remove(source.identity);
            opened.clear();opened.put(source.identity,source);opened.putAll(prior);
            saveOpened();openedOrderChanged=true;
            if(priorBook==null&&!sourceBooks.containsKey(source.identity)&&
                CloudSyncJob.hasNewFiles(this,Collections.emptyList(),Collections.singletonList(source)))
                CloudSyncJob.filesAdded(this);
            ContinueWidget.opened(this,source);
            if(priorBook==null||source.size!=priorBook.size||source.modified!=priorBook.modified||source.isDocument())
                refreshOpenedCopies();
        }
        Book b=bookEdits.apply(source);
        Intent reader=new Intent(this,ReaderActivity.class).putExtra("name",b.name)
            .putExtra("location",b.location).putExtra("title",b.displayTitle()).putExtra("author",b.author)
            .putExtra(LibraryTransferActivity.BOOK,b.json().toString())
            .putExtra("metadataEdited",bookEdits.hasDisplayEdits(b.identity))
            .putExtra("seriesKey",b.series.isEmpty()?"":b.seriesKey())
            .putExtra("hasBookTitle",!b.title.trim().isEmpty())
            .putExtra("modified",b.modified).putExtra("size",b.size)
            .putExtra("resume",resume);
        if(note!=null)reader.putExtra(ReaderActivity.OPEN_NOTE,note);
        ArrayList<String> nextIds=new ArrayList<>(),nextTitles=new ArrayList<>();
        List<Book> volumes=nextVolumes(b);
        for(Book next:volumes){
            nextIds.add(next.identity);
            nextTitles.add(next.displayTitle());
        }
        Book queued=nextQueued(b,volumes);
        if(queued!=null){
            nextIds.add(queued.identity);
            reader.putExtra(ReaderActivity.QUEUED_TITLE,queued.displayTitle());
        }
        reader.putStringArrayListExtra(ReaderActivity.NEXT_VOLUME_IDS,nextIds)
            .putStringArrayListExtra(ReaderActivity.NEXT_VOLUME_TITLES,nextTitles);
        addRecentBooks(reader,b);
        readerInFlight=true;
        startActivityForResult(reader,READ_BOOK);
    }

    private void addRecentBooks(Intent reader,Book current){
        ArrayList<Book> recent=new ArrayList<>();
        ArrayList<String> books=new ArrayList<>(),paths=new ArrayList<>();
        for(Book item:opened.values()){
            if(item.identity.equals(current.identity)||shelves.archive.contains(item.identity))continue;
            recent.add(bookEdits.apply(item));
            if(recent.size()==5)break;
        }
        if(recent.isEmpty())return;
        List<Book> visible=new ArrayList<>(recent);
        visible.add(current);
        for(Book item:recent){
            books.add(item.json().toString());
            String label="";
            if(visible.stream().anyMatch(other->other!=item&&other.displayTitle().equals(item.displayTitle())&&
                    other.author.equals(item.author)&&other.type().equals(item.type()))){
                String path=item.identity.startsWith("/")?item.identity:Uri.parse(item.location).getLastPathSegment();
                File parent=path==null?null:new File(path).getParentFile();
                label=(parent==null?"":parent.getName()+"/")+item.name;
            }
            paths.add(label);
        }
        reader.putStringArrayListExtra(ReaderActivity.RECENT_BOOKS,books)
            .putStringArrayListExtra(ReaderActivity.RECENT_PATHS,paths);
    }
    private List<Book> nextVolumes(Book current){
        if(current.series.isEmpty())return Collections.emptyList();
        String series=current.seriesKey();
        String currentKey=volumeKey(current);
        Book numberedNext=null;
        Map<String,Book> unread=new LinkedHashMap<>();
        Set<String> read=new HashSet<>();
        for(Book source:sourceBooks.values()){
            Book candidate=bookEdits.apply(source);
            String key=volumeKey(candidate);
            if(currentKey.equals(key)||!series.equals(candidate.seriesKey()))continue;
            if(readingStatus.isRead(candidate.identity))read.add(key);
            if(!visibleSource(candidate)||shelves.archive.contains(candidate.identity)
                    ||(!candidate.isDocument()&&!new File(candidate.location).isFile()))continue;
            if(current.volume>0&&candidate.volume>0){
                if(candidate.volume>current.volume&&(numberedNext==null||candidate.volume<numberedNext.volume))
                    numberedNext=candidate;
            }else unread.putIfAbsent(key,candidate);
        }
        if(numberedNext!=null)return Collections.singletonList(numberedNext);
        unread.keySet().removeAll(read);
        List<Book> choices=new ArrayList<>(unread.values());
        choices.sort(Comparator.comparing(Book::displayTitle,java.text.Collator.getInstance()));
        return choices;
    }
    void yearPaging(boolean active){winter.paging(active);}
    Book yearBook(Book book){return bookEdits.apply(book);}
    void yearCovers(LibraryCoverTile.CoverStack stack,List<Book> books){stack.bind(books,covers,rules);}
    static int distinctBooks(List<Book> files){
        Set<String> keys=new HashSet<>();
        for(Book file:files)keys.add(volumeKey(file));
        return keys.size();
    }
    static String volumeKey(Book book){
        return book.fingerprint.isEmpty()?"file:"+book.identity:"hash:"+book.fingerprint;
    }
    private void saveOpened(){
        JSONArray a=new JSONArray();for(Book item:opened.values())a.put(item.json());
        getPreferences(0).edit().putString("opened",a.toString()).apply();
    }
    private void leaveLibrary(){
        if(openingBook.getVisibility()==View.VISIBLE){
            ++openRequest;
            readingSession.enter(null);
            hideOpeningBook();
            return;
        }
        if(shelfKey!=null&&!deleting)leaveScope();
        else if(selecting()&&!deleting)clearSelection();
        else if(!inLibrary())leaveScope();
        else if(filtered()&&!deleting)setStatusFilter(StatusFilter.ALL);
        else if(!deleting){
            readingSession.enter(null);
            finish();
        }
    }
    private void hideOpeningBook(){
        shortcutOpening=false;
        openingBook.setVisibility(View.GONE);
    }
    // The API 33+ callback is registered in onCreate. Older Android calls this override.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){leaveLibrary();}
    @Override protected void onDestroy(){
        if(textSearch!=null)textSearch.close();
        cloudDownloads.cancel();
        if(editionSession!=null)editionSession.close();
        main.removeCallbacks(applySearch);sampleWorker.shutdownNow();shareWorker.shutdownNow();worker.shutdownNow();covers.close();super.onDestroy();
    }
    private static class LibraryRow{
        final Book book;
        final String title,group,series,parentKey;
        final List<Book> members;
        boolean expanded;
        String special;
        LibraryRow(Book book){this(book,null);}
        LibraryRow(Book book,String parentKey){
            this.book=book;this.title=book.displayTitle();group=null;series=null;this.parentKey=parentKey;
            members=Collections.emptyList();
        }
        LibraryRow(Book book,String title,String group,String series){
            this.book=book;this.title=title;this.group=group;this.series=series;
            parentKey=null;members=new ArrayList<>();
        }
        boolean isCollection(){return group!=null||series!=null;}
        String commonAuthor(){
            if(book.author.isEmpty())return "";
            for(Book b:members)if(!book.author.equals(b.author))return "";
            return book.author;
        }
        int localCount(){
            int count=0;
            for(Book b:members)if(!(b instanceof CloudLibrary.Remote))count++;
            return count;
        }
        String key(){return special!=null?special:group!=null?"group:"+group:"series:"+series;}
        String expansionKey(){return "expanded:"+key();}
        String rowKey(){return isCollection()?expansionKey():(parentKey==null?"":parentKey+"\n")+"book:"+book.identity;}
    }

    private static final class LibraryAnchor {
        final String key;
        final int index,top;
        LibraryAnchor(String key,int index,int top){this.key=key;this.index=index;this.top=top;}
        Bundle save(){
            Bundle values=new Bundle();
            values.putString("key",key);
            values.putInt("index",index);
            values.putInt("top",top);
            return values;
        }
        static LibraryAnchor read(Bundle values){
            return values==null?null:new LibraryAnchor(values.getString("key",""),values.getInt("index"),values.getInt("top"));
        }
    }

    private class BookAdapter extends BaseAdapter {
        private int lastFirst=-1,lastEnd=-1,direction=1;
        @Override public void notifyDataSetChanged(){
            lastFirst=lastEnd=-1;
            covers.prefetch(Collections.emptyList(),rules);
            super.notifyDataSetChanged();
        }
        void prefetch(int first,int count){
            int end=first+count;
            if(first==lastFirst&&end==lastEnd)return;
            if(lastFirst>=0)direction=first<lastFirst||first==lastFirst&&end<lastEnd?-1:1;
            else if(first==0)direction=1;
            lastFirst=first;
            lastEnd=end;
            if(count==0||libraryMode==LibraryMode.COMPACT){
                covers.prefetch(Collections.emptyList(),rules);
                return;
            }
            // Count individual images, including the two covers of a stack.
            int start=direction>0?libraryIndex(end):libraryIndex(first)-1;
            List<Book> next=new ArrayList<>(2);
            for(int i=start;i>=0&&i<libraryRows.size()&&next.size()<2;i+=direction){
                LibraryRow row=libraryRows.get(i);
                if(!row.isCollection())next.add(row.book);
                else if(libraryMode==LibraryMode.COVERS||!LibraryShelves.FAVORITES.equals(row.special)){
                    for(int j=0;j<Math.min(2,row.members.size())&&next.size()<2;j++)next.add(row.members.get(j));
                }
            }
            covers.prefetch(next,rules);
        }
        int libraryIndex(int displayIndex){return Math.max(0,displayIndex-folders.size())*(libraryMode==LibraryMode.COVERS?coverColumns:1);}
        int displayIndex(int libraryIndex){return folders.size()+(libraryMode==LibraryMode.COVERS?libraryIndex/coverColumns:libraryIndex);}
        public int getCount(){
            return folders.size()+(libraryMode==LibraryMode.COVERS?(libraryRows.size()+coverColumns-1)/coverColumns:libraryRows.size());
        }
        public LibraryRow getItem(int i){return i<folders.size()?null:libraryRows.get(libraryIndex(i));}
        public long getItemId(int i){return i;}
        @Override public int getViewTypeCount(){return 4;}
        @Override public int getItemViewType(int i){
            if(i<folders.size())return 3;
            return libraryMode==LibraryMode.COVERS?2:libraryMode==LibraryMode.COMPACT?1:0;
        }
        public View getView(int i,View recycled,ViewGroup parent){
            if(i<folders.size()){
                FolderRow row=recycled==null?new FolderRow():(FolderRow)recycled;
                row.bind(folders.get(i));
                return row;
            }
            if(libraryMode==LibraryMode.COVERS){
                CoverLine row=recycled==null?new CoverLine():(CoverLine)recycled;
                row.bind(libraryIndex(i));
                return row;
            }
            BookRow row=recycled==null?new BookRow(libraryMode==LibraryMode.COMPACT):(BookRow)recycled;
            row.bind(getItem(i));
            return row;
        }
    }

    private final class FolderRow extends LinearLayout {
        final TextView name=label("",16,INK),count=label("",14,MUTED);
        FolderRow(){
            super(LibraryActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(20),dp(10),dp(16),dp(10));
            setMinimumHeight(dp(60));
            ImageView icon=new ImageView(getContext()),arrow=new ImageView(getContext());
            icon.setImageResource(R.drawable.library_open_file);
            arrow.setImageResource(R.drawable.library_disclosure);
            bindAppearance(icon,a->icon.setColorFilter(a.accent));
            bindAppearance(arrow,a->arrow.setColorFilter(a.muted));
            addView(icon,dp(26),dp(26));
            name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(dp(14),0,dp(8),0);
            addView(name,new LayoutParams(0,-2,1));
            count.setPadding(0,0,dp(8),0);
            addView(count);
            addView(arrow,dp(18),dp(18));
        }
        void bind(LibraryFolders.Row child){
            name.setText(child.denied?getString(R.string.book_folder_disconnected,child.name):child.name);
            count.setText(child.denied?"":String.valueOf(child.count));
            count.setContentDescription(child.denied?null:getString(R.string.books_count,child.count));
        }
    }

    private final class CoverLine extends LinearLayout {
        CoverLine(){
            super(LibraryActivity.this);
            setGravity(Gravity.TOP);
            setBaselineAligned(false);
            setPadding(dp(16),dp(7),dp(16),dp(9));
        }
        void bind(int start){
            while(getChildCount()>coverColumns)removeViewAt(getChildCount()-1);
            for(int i=getChildCount();i<coverColumns;i++){
                LayoutParams params=new LayoutParams(0,-2,1);
                if(i>0)params.setMarginStart(dp(10));
                addView(new LibraryCoverTile(LibraryActivity.this),params);
            }
            for(int i=0;i<coverColumns;i++){
                LibraryCoverTile tile=(LibraryCoverTile)getChildAt(i);
                int index=start+i;
                tile.setVisibility(index<libraryRows.size()?View.VISIBLE:View.INVISIBLE);
                if(index>=libraryRows.size())continue;
                LibraryRow row=libraryRows.get(index);
                if(row.isCollection()){
                    tile.bindCollection(row.title,row.group!=null,row.special,row.members,selecting(),selectedMembers(row),covers,rules,
                        ()->activateLibraryRow(row,false),()->activateLibraryRow(row,true));
                    continue;
                }
                Book book=row.book;
                if(book instanceof CloudLibrary.Remote){
                    tile.badges.reset();
                    String label=cloudLabel(book);
                    tile.bind(book,null,volumeLabel(book,seriesShelf())+label,-1,false,false,false,covers,rules,
                        ()->activateLibraryRow(row,false),()->activateLibraryRow(row,true),null);
                    tile.setContentDescription(cloudDescription(book,volumeLabel(book,seriesShelf())+label));
                    continue;
                }
                String byline=showCopies?displayPath(book):book.author;
                if(seriesShelf()&&book.volume>0){
                    String volume=getString(R.string.volume_number,java.text.NumberFormat.getInstance(
                        getResources().getConfiguration().getLocales().get(0)).format(book.volume));
                    byline=showCopies?volume+" — "+displayPath(book):volume;
                }
                if(byline.isEmpty())byline=book.type();
                boolean selecting=selecting();
                bindBadges(tile.badges,book);
                tile.bind(book,queueRank(book),byline,readingProgress(book),selecting,isRowSelected(book),hasCloudCopy(book),covers,rules,
                    ()->activateLibraryRow(row,false),()->activateLibraryRow(row,true),
                    !selecting&&!deleting?anchor->showBookActions(book):null);
            }
        }
    }

    private int selectedMembers(LibraryRow row){
        if(selection.isEmpty())return 0;
        int count=0;
        for(Book member:row.members)if(isRowSelected(member))count++;
        return count;
    }

    private int readingProgress(Book book){
        return readingProgress(rowFiles.get(book.identity));
    }

    private int readingProgress(List<Book> files){
        int progress=-1;
        for(Book file:files){
            if(readingStatus.isRead(file.identity))return 100;
            progress=Math.max(progress,readingStatus.progress(file.identity));
        }
        return progress;
    }

    private class BookRow extends LinearLayout {
        private final TextView subtitle, details;
        private final BookBadges badges;
        private final LibraryCoverTile.QueueTitle heading;
        private final ImageView cover,selectionMark,star,cloudBadge,copyBadge;
        private final FrameLayout thumb;
        private LibraryCoverTile.CoverStack stack;
        private final Button bookActions;
        private final FrameLayout actions;
        private final ImageView chevron;
        private final LinearLayout progressRow;
        private final ProgressBar bookProgress;
        private final TextView percent;
        private boolean collection,nested;
        private LibraryRow boundRow;
        private final boolean compact;
        private ReadingAppearance rowAppearance;
        BookRow(boolean compact){
            super(LibraryActivity.this);
            this.compact=compact;
            setGravity(Gravity.CENTER_VERTICAL);
            thumb=new FrameLayout(LibraryActivity.this);
            bindAppearance(thumb,a->thumb.setBackground(shape(a.control,5)));thumb.setClipToOutline(true);
            addView(thumb,new LayoutParams(dp(43),dp(60)));
            if(compact)thumb.setVisibility(View.GONE);
            thumb.addView(new LibraryCoverTile.MiniCover(LibraryActivity.this),-1,-1);
            cover=new ImageView(LibraryActivity.this);cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
            bindAppearance(cover,a->cover.setBackgroundColor(a.control));
            thumb.addView(cover,-1,-1);
            copyBadge=compact?null:LibraryCoverTile.addCopyBadge(LibraryActivity.this,thumb,false);
            cloudBadge=new ImageView(LibraryActivity.this);
            cloudBadge.setImageResource(R.drawable.library_cloud);
            cloudBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            cloudBadge.setPadding(dp(2),dp(2),dp(2),dp(2));
            bindAppearance(cloudBadge,a->{
                cloudBadge.setBackground(shape(a.paper,5));
                cloudBadge.setImageTintList(ColorStateList.valueOf(a.accent));
            });
            thumb.addView(cloudBadge,new FrameLayout.LayoutParams(dp(21),dp(21),Gravity.BOTTOM|Gravity.END));
            star=new ImageView(LibraryActivity.this);
            star.setImageResource(R.drawable.library_star);
            star.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            star.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            bindAppearance(star,a->{
                star.setImageTintList(ColorStateList.valueOf(a.accent));
                star.setBackground(buttonBackground(ReadingAppearance.mix(a.paper,a.accent,.1f),a.pressed,8));
            });
            addView(star,new LayoutParams(dp(compact?32:43),dp(compact?32:60)));

            LinearLayout info=new LinearLayout(LibraryActivity.this);info.setOrientation(LinearLayout.VERTICAL);info.setPadding(compact?0:dp(12),0,0,0);
            addView(info,new LayoutParams(0,-2,1));
            TextView title=label("",compact?15:16,INK);themedText(title,INK,Typeface.BOLD);
            boolean large=getResources().getConfiguration().fontScale>=1.35f;
            title.setMaxLines(large?4:2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if(large)title.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NORMAL);
            title.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            heading=new LibraryCoverTile.QueueTitle(LibraryActivity.this,title);
            info.addView(heading,new LayoutParams(-2,-2));
            LinearLayout byline=new LinearLayout(LibraryActivity.this);
            byline.setGravity(Gravity.CENTER_VERTICAL);
            badges=new BookBadges(LibraryActivity.this,false);
            byline.addView(badges);
            subtitle=label("",13,MUTED);subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            subtitle.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            subtitle.setMaxLines(2);
            byline.addView(subtitle,new LayoutParams(0,-2,1));
            info.addView(byline,new LayoutParams(-1,-2));
            details=label("",11,MUTED);details.setPadding(0,dp(2),0,0);info.addView(details);
            details.setSingleLine();details.setEllipsize(TextUtils.TruncateAt.END);
            details.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            if(compact)details.setVisibility(View.GONE);
            progressRow=new LinearLayout(LibraryActivity.this);progressRow.setGravity(Gravity.CENTER_VERTICAL);
            progressRow.setPadding(0,dp(3),0,0);
            bookProgress=new ProgressBar(LibraryActivity.this,null,android.R.attr.progressBarStyleHorizontal);
            bookProgress.setMax(100);
            bindAppearance(bookProgress,a->{
                bookProgress.setProgressTintList(ColorStateList.valueOf(a.accent));
                bookProgress.setProgressBackgroundTintList(ColorStateList.valueOf(a.line));
            });
            progressRow.addView(bookProgress,new LayoutParams(0,dp(3),1));
            percent=label("",11,GREEN);percent.setPadding(dp(7),0,0,0);
            progressRow.addView(percent);
            info.addView(progressRow,new LayoutParams(-1,-2));
            if(compact)progressRow.setVisibility(View.GONE);
            bookActions=button("⋮",false,null);
            bookActions.setFocusable(false);
            bookActions.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,22);bookActions.setMinWidth(0);bookActions.setPadding(0,0,0,0);
            bookActions.setTooltipText(getString(R.string.book_actions));
            bindAppearance(bookActions,a->{
                bookActions.setBackground(buttonBackground(Color.TRANSPARENT,a.pressed,12));bookActions.setPadding(0,0,0,0);
            });
            actions=new FrameLayout(LibraryActivity.this);
            actions.addView(bookActions,new FrameLayout.LayoutParams(-1,-1));
            selectionMark=new ImageView(LibraryActivity.this);
            selectionMark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            selectionMark.setScaleType(ImageView.ScaleType.CENTER);
            actions.addView(selectionMark,new FrameLayout.LayoutParams(-1,-1));
            LinearLayout controls=this;
            if(large){
                controls=new LinearLayout(LibraryActivity.this);
                controls.setOrientation(LinearLayout.VERTICAL);
                addView(controls,new LayoutParams(dp(48),-2));
            }
            controls.addView(actions,new LayoutParams(dp(48),dp(48)));
            chevron=new ImageView(LibraryActivity.this);
            chevron.setImageResource(R.drawable.library_disclosure);
            chevron.setScaleType(ImageView.ScaleType.CENTER);
            bindAppearance(chevron,a->chevron.setImageTintList(ColorStateList.valueOf(a.accent)));
            chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            controls.addView(chevron,new LayoutParams(dp(48),dp(48)));
            bindAppearance(this,a->paintRow(a));
        }
        private void paintRow(ReadingAppearance a){
            rowAppearance=a;
            setBackground(isActivated()?new ColorDrawable(ReadingAppearance.mix(a.paper,a.accent,.10f)):null);
            int space=dp(compact?4:nested?7:10);
            setPadding(dp(16)+dp(nested?22:2),space,dp(16)+dp(2),space);
        }
        void bind(LibraryRow row){
            animate().cancel();setTranslationY(0);setAlpha(1f);
            chevron.animate().cancel();
            boundRow=row;
            cloudBadge.setVisibility(GONE);
            if(copyBadge!=null)copyBadge.setVisibility(GONE);
            subtitle.setContentDescription(null);
            details.setContentDescription(null);
            setContentDescription(null);
            star.setOnClickListener(null);
            star.setClickable(false);
            Book book=row.book;
            collection=row.isCollection();
            nested=row.parentKey!=null;
            boolean favorite=LibraryShelves.FAVORITES.equals(row.special);
            boolean automatic=SmartShelves.isSmart(row.special);
            star.setImageResource(automatic?R.drawable.library_search:R.drawable.library_star);
            star.setVisibility(favorite||automatic?View.VISIBLE:View.GONE);
            boolean stacked=collection&&!compact&&!favorite&&!automatic&&row.members.size()>1;
            thumb.setVisibility(compact||favorite||automatic||stacked?View.GONE:View.VISIBLE);
            if(stacked){
                if(stack==null){
                    stack=new LibraryCoverTile.CoverStack(LibraryActivity.this,true);
                    addView(stack,0,new LayoutParams(dp(43),dp(60)));
                }
                stack.bind(row.members,covers,rules);
            }
            if(stack!=null)stack.setVisibility(stacked?View.VISIBLE:View.GONE);
            if(compact)((LayoutParams)star.getLayoutParams()).setMarginEnd(dp(10));
            if(rowAppearance!=appearance)repaint(this);
            boolean selecting=selecting();
            chevron.setVisibility(collection&&!selecting?View.VISIBLE:View.GONE);
            chevron.setRotation(row.expanded?90:0);
            boolean showActions=!selecting&&!deleting;
            bookActions.setVisibility(showActions?View.VISIBLE:View.INVISIBLE);
            selectionMark.setVisibility(selecting&&(!collection||row.localCount()>0)?View.VISIBLE:View.GONE);
            int members=collection?selectedMembers(row):0;
            boolean selected=collection?members>0&&members==row.localCount():isRowSelected(book);
            setActivated(selected);
            if(selecting){
                selectionMark.setImageResource(selected?R.drawable.library_checked:R.drawable.library_unchecked);
                selectionMark.setImageTintList(ColorStateList.valueOf(selected?appearance.accent:
                    ReadingAppearance.mix(appearance.paper,appearance.muted,.65f)));
            }
            if(Build.VERSION.SDK_INT>=30)setStateDescription(selecting?getString(selected?R.string.book_selected:R.string.book_not_selected):
                collection&&!automatic?getString(row.expanded?R.string.collection_expanded:R.string.collection_collapsed):null);
            paintRow(appearance);
            boolean paths=showCopies&&!collection;
            details.setVisibility(!compact||paths?View.VISIBLE:View.GONE);
            details.setEllipsize(paths?TextUtils.TruncateAt.MIDDLE:TextUtils.TruncateAt.END);
            if(row.isCollection()){
                badges.reset();
                progressRow.setVisibility(View.GONE);
                heading.bind(row.title,null);
                if(showActions){
                    bookActions.setContentDescription(getString(automatic?R.string.smart_actions:R.string.actions_for_book,row.title));
                    bookActions.setOnClickListener(v->showShelfActions(v,row));
                }
                String name=automatic?getString(R.string.smart_shelf):row.special!=null?row.members.get(0).displayTitle():row.group!=null?getString(R.string.group):
                    row.commonAuthor().isEmpty()?getString(R.string.series):row.commonAuthor();
                String count=getString(row.group!=null?R.string.books_count:R.string.volumes_count,row.members.size());
                int missing=row.series==null?0:row.members.size()-row.localCount();
                CharSequence summary=members>0&&!selected?members+"/"+row.localCount():
                    LibraryCoverTile.withCloudCount(LibraryActivity.this,count,missing);
                subtitle.setContentDescription(compact&&missing>0?count+", "+getString(R.string.cloud_volumes,missing)+", "+name:null);
                details.setContentDescription(!compact&&missing>0?count+", "+getString(R.string.cloud_volumes,missing):null);
                if(LibraryShelves.QUEUE.equals(row.special)){
                    subtitle.setText(summary);
                    details.setVisibility(View.GONE);
                }else{
                    subtitle.setText(compact?TextUtils.concat(summary," — ",name):LibraryCoverTile.shelfText(name));
                    details.setText(summary);
                }
                if(!favorite&&!automatic&&!stacked)bindCover(row.members.get(0),row.title);
                return;
            }
            if(book instanceof CloudLibrary.Remote){
                badges.reset();
                progressRow.setVisibility(View.GONE);
                boolean preview=!compact&&!((CloudLibrary.Remote)book).preview.isEmpty();
                thumb.setVisibility(preview?View.VISIBLE:View.GONE);
                if(preview){
                    bindCover(book,book.displayTitle());
                    cloudBadge.setVisibility(View.VISIBLE);
                }
                star.setImageResource(((CloudLibrary.Remote)book).downloadable?R.drawable.library_cloud:R.drawable.library_file);
                star.setVisibility(preview?View.GONE:View.VISIBLE);
                star.setOnClickListener(v->activateLibraryRow(row,false));
                star.setFocusable(false);
                bookActions.setVisibility(View.GONE);
                selectionMark.setVisibility(View.GONE);
                heading.bind(book.displayTitle(),null);
                String byline=book.author.isEmpty()?book.type():book.author+", "+book.type();
                String label=volumeLabel(book,nested||seriesShelf())+cloudLabel(book);
                setContentDescription(cloudDescription(book,label));
                subtitle.setText(compact?label+", "+byline:LibraryCoverTile.shelfText(byline));
                details.setText(label);
                details.setVisibility(compact?View.GONE:View.VISIBLE);
                return;
            }
            bindBadges(badges,book);
            heading.bind(book.displayTitle(),queueRank(book));
            String author=book.author.isEmpty()?book.subtitle(LibraryActivity.this):book.author;
            if(author==null)author="";
            else if(book.author.isEmpty()&&author.startsWith("/"))author=new File(author).getName();
            String volume=volumeLabel(book,nested||seriesShelf());
            boolean synced=hasCloudCopy(book);
            String format=volume+book.type();
            details.setText(paths?displayPath(book):format);
            int progress=readingProgress(book);
            if(compact){
                String status=progress==100?getString(R.string.finished):progress<0?"":progress+"%";
                List<String> fields=new ArrayList<>(3);
                fields.add(format);
                if(!status.isEmpty())fields.add(status);
                String description=author;
                if(!description.isEmpty())fields.add(description);
                String line=String.join(" — ",fields);
                subtitle.setText(synced?TextUtils.concat(LibraryCoverTile.withCopy(LibraryActivity.this,format),
                    line.substring(format.length())):line);
                if(synced)subtitle.setContentDescription(line+", "+getString(R.string.sync_copy));
            }else{
                subtitle.setText(paths?format+" — "+author:LibraryCoverTile.shelfText(author));
                if(synced){
                    copyBadge.setVisibility(VISIBLE);
                    details.setContentDescription(details.getText()+", "+getString(R.string.sync_copy));
                }
                bindProgress(progress);
            }
            if(showActions){
                bookActions.setContentDescription(getString(R.string.actions_for_book,book.displayTitle()));
                bookActions.setOnClickListener(v->showBookActions(book));
            }
            bindCover(book,book.displayTitle());
        }
        private void bindCover(Book book,String title){
            if(compact)return;
            cover.setContentDescription(getString(R.string.cover_of,title));
            covers.bind(cover,book,rules);
        }
        void animateEntry(float fromY,float fromAlpha){
            setTranslationY(fromY);setAlpha(fromAlpha);
            animate().translationY(0).alpha(1f).setDuration(COLLECTION_ANIMATION_MS)
                .setInterpolator(new DecelerateInterpolator()).start();
        }
        void animateChevron(float fromAngle,boolean expanded){
            chevron.setRotation(fromAngle);
            chevron.animate().rotation(expanded?90:0).setDuration(COLLECTION_ANIMATION_MS)
                .setInterpolator(new DecelerateInterpolator()).start();
        }
        private void bindProgress(int progress){
            boolean read=progress==100;
            progressRow.setVisibility(progress>=0?View.VISIBLE:View.GONE);
            bookProgress.setVisibility(read?View.GONE:View.VISIBLE);
            bookProgress.setProgress(Math.max(0,progress));
            percent.setText(read?getString(R.string.finished):progress+"%");
            percent.setPadding(read?0:dp(7),0,0,0);
        }
    }
}
