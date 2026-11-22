import React, { useState, useEffect } from 'react';
import { 
  Users, FileText, Activity, Server, AlertTriangle, CheckCircle, 
  Clock, Cpu, Zap, ShieldAlert, Network, Scale, Sliders, Eye
} from 'lucide-react';
import { motion, AnimatePresence } from 'framer-motion';
import { GraphIntelligence } from './components/GraphIntelligence';
import { DecisionInspectorDrawer, type DecisionRecord } from './components/DecisionInspectorDrawer';
import { PolicyPlayground } from './components/PolicyPlayground';
import { AppealQueue } from './components/AppealQueue';

function App() {
  const [isDarkMode, setIsDarkMode] = useState(false);
  const [activeTab, setActiveTab] = useState('dashboard');
  const [flags, setFlags] = useState<any[]>([]);
  const [leaderboard, setLeaderboard] = useState<any[]>([]);
  const [audit, setAudit] = useState<any[]>([]);
  const [classifierInput, setClassifierInput] = useState('You are a disgusting idiot, get off this platform and die.');
  const [classifierResult, setClassifierResult] = useState<any>(null);
  const [isClassifying, setIsClassifying] = useState(false);
  
  // Decision Inspector Drawer State
  const [selectedInspectorRecord, setSelectedInspectorRecord] = useState<DecisionRecord | null>(null);
  const [pendingAppealsCount, setPendingAppealsCount] = useState<number>(2);

  useEffect(() => {
    if (isDarkMode) {
      document.documentElement.classList.add('dark');
    } else {
      document.documentElement.classList.remove('dark');
    }
  }, [isDarkMode]);

  useEffect(() => {
    fetch('http://localhost:8080/api/v1/admin/flags')
      .then(r => r.json())
      .then(data => setFlags(data.length ? data : mockFlags))
      .catch(() => setFlags(mockFlags));

    fetch('http://localhost:8080/api/v1/admin/leaderboard')
      .then(r => r.json())
      .then(data => setLeaderboard(data.length ? data : mockLeaderboard))
      .catch(() => setLeaderboard(mockLeaderboard));

    fetch('http://localhost:8080/api/v1/admin/audit')
      .then(r => r.json())
      .then(data => setAudit(data.length ? data : mockAudit))
      .catch(() => setAudit(mockAudit));
  }, []);

  const runClassification = async (customText?: string) => {
    const textToRun = customText !== undefined ? customText : classifierInput;
    if (customText !== undefined) {
      setClassifierInput(customText);
    }
    setIsClassifying(true);
    try {
      const res = await fetch('http://localhost:8080/api/v1/admin/classify', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ text: textToRun })
      });
      if (res.ok) {
        const data = await res.json();
        setClassifierResult(data);
      }
    } catch (e) {
      console.error("Classifier error", e);
    } finally {
      setIsClassifying(false);
    }
  };

  const handleAction = async (endpoint: string, payload: any) => {
    try {
      await fetch(`http://localhost:8080/api/v1/admin/${endpoint}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload)
      });
      // Refresh flags
      fetch('http://localhost:8080/api/v1/admin/flags')
        .then(r => r.json())
        .then(data => setFlags(data.length ? data : mockFlags));
    } catch (e) {
      console.error("Action failed", e);
    }
  };

  const navItemClass = (tab: string) =>
    `flex items-center gap-3 cursor-pointer px-3 py-2 text-sm font-medium rounded-none transition-colors ${activeTab === tab
      ? 'bg-orange-50 dark:bg-orange-500/10 text-orange-600 dark:text-orange-500 font-semibold'
      : 'text-gray-500 dark:text-zinc-400 hover:text-gray-900 dark:text-zinc-100 hover:bg-gray-50 dark:hover:bg-zinc-800/50'
    }`;

  return (
    <div className="min-h-screen flex bg-[#FAFAFA] dark:bg-black font-sans selection:bg-orange-100 selection:text-orange-900">

      {/* Sidebar */}
      <div className="w-64 bg-white dark:bg-zinc-900 border-r border-gray-200 dark:border-zinc-800 px-4 py-6 flex flex-col gap-8 h-screen sticky top-0">
        <div className="flex items-center gap-2 px-3">
          <div className="w-6 h-6 bg-orange-500 text-white flex items-center justify-center font-bold text-xs">
            S
          </div>
          <h1 className="text-lg font-semibold text-gray-900 dark:text-zinc-100 tracking-tight">Shhmods</h1>
        </div>

        <nav className="flex flex-col gap-1 flex-1">
          <div className={navItemClass('dashboard')} onClick={() => setActiveTab('dashboard')}>
            <Activity className="w-4 h-4" /> Home
          </div>
          <div className={navItemClass('flags')} onClick={() => setActiveTab('flags')}>
            <AlertTriangle className="w-4 h-4" /> Flag Queue
            {flags.length > 0 && <span className="ml-auto bg-gray-100 dark:bg-zinc-800 text-gray-600 dark:text-zinc-400 text-xs py-0.5 px-2 font-medium border border-gray-200 dark:border-zinc-800">{flags.length}</span>}
          </div>
          <div className={navItemClass('appeals')} onClick={() => setActiveTab('appeals')}>
            <Scale className="w-4 h-4" /> Appeals Queue
            {pendingAppealsCount > 0 && (
              <span className="ml-auto bg-amber-100 dark:bg-amber-500/20 text-amber-700 dark:text-amber-400 text-xs py-0.5 px-2 font-mono font-bold border border-amber-200 dark:border-amber-500/30">
                {pendingAppealsCount}
              </span>
            )}
          </div>
          <div className={navItemClass('playground')} onClick={() => setActiveTab('playground')}>
            <Sliders className="w-4 h-4" /> Policy Simulation
          </div>
          <div className={navItemClass('graph')} onClick={() => setActiveTab('graph')}>
            <Network className="w-4 h-4" /> Graph Intelligence
            <span className="ml-auto bg-red-100 dark:bg-red-500/20 text-red-600 dark:text-red-400 text-xs py-0.5 px-2 font-mono font-medium border border-red-200 dark:border-red-500/30">3</span>
          </div>
          <div className={navItemClass('classifier')} onClick={() => { setActiveTab('classifier'); if (!classifierResult) runClassification(); }}>
            <Cpu className="w-4 h-4" /> ONNX Classifier
          </div>
          <div className={navItemClass('leaderboard')} onClick={() => setActiveTab('leaderboard')}>
            <Users className="w-4 h-4" /> Trust Analytics
          </div>
          <div className={navItemClass('audit')} onClick={() => setActiveTab('audit')}>
            <FileText className="w-4 h-4" /> Immutable Ledger
          </div>
        </nav>

        <div className="mt-auto pt-4 border-t border-gray-100 dark:border-zinc-800/50">
          <div className="flex items-center gap-2 text-xs font-medium text-gray-500 dark:text-zinc-400 px-3">
            <Server className="w-3.5 h-3.5 text-green-500" />
            Decision Engine Online
          </div>
          <div className="mt-4 flex justify-center">
            <button 
              onClick={() => setIsDarkMode(!isDarkMode)} 
              className="w-full py-1.5 px-3 text-xs font-medium border border-gray-200 dark:border-zinc-800 text-gray-700 dark:text-zinc-300 hover:bg-gray-50 dark:hover:bg-zinc-800/50 transition-colors"
            >
              {isDarkMode ? "Switch to Light mode" : "Switch to Dark mode"}
            </button>
          </div>
        </div>
      </div>

      {/* Main Content Area */}
      <div className="flex-1 p-10 overflow-auto">
        <div className="max-w-5xl mx-auto">

          <AnimatePresence mode="wait">
            {activeTab === 'dashboard' && (
              <motion.div key="dashboard" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }} className="space-y-8">
                <div>
                  <h2 className="text-2xl font-semibold text-gray-900 dark:text-zinc-100 tracking-tight">Home Overview</h2>
                  <p className="text-gray-500 dark:text-zinc-400 text-sm mt-1">Multi-signal moderation engine telemetry and active cluster graphs.</p>
                </div>

                <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
                  <StatCard title="Active Clusters" value="12" icon={<Activity className="text-gray-400 dark:text-zinc-500 w-4 h-4" />} trend="+3 this hour" />
                  <StatCard title="Auto-Resolved" value="98.2%" icon={<CheckCircle className="text-gray-400 dark:text-zinc-500 w-4 h-4" />} trend="Deterministic Engine" />
                  <StatCard title="Avg Latency" value="14ms" icon={<Clock className="text-gray-400 dark:text-zinc-500 w-4 h-4" />} trend="PostgreSQL Native" />
                </div>

                <div className="grid grid-cols-1 lg:grid-cols-3 gap-4">
                  <div className="lg:col-span-2">
                    <GraphIntelligence variant="compact" onExpand={() => setActiveTab('graph')} />
                  </div>
                  <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-5 shadow-xs flex flex-col justify-between">
                    <div>
                      <div className="flex items-center justify-between mb-4">
                        <h3 className="text-sm font-semibold text-gray-900 dark:text-zinc-100">Recent Ledger Commits</h3>
                        <span className="text-xs font-mono text-gray-400">Triggered</span>
                      </div>
                      <div className="space-y-3">
                        {(audit.length ? audit.slice(0, 4) : mockAudit.slice(0, 3)).map((item: any, i: number) => (
                          <div 
                            key={i} 
                            onClick={() => setSelectedInspectorRecord({
                              id: item.audit_id || `audit_${i}`,
                              decision: item.action_type || 'BLOCK',
                              action_type: item.action_type,
                              action_timestamp: item.action_timestamp,
                              content_text: item.action_details || 'Recorded ledger entry',
                              reason: item.reference_type,
                              signals: {
                                spam_trust: 74.0,
                                onnx_toxicity_score: 0.88,
                                coord_risk_score: 0.12
                              }
                            })}
                            className="flex justify-between items-center text-xs pb-2 border-b border-gray-100 dark:border-zinc-800 last:border-none cursor-pointer hover:text-orange-500 transition-colors"
                          >
                            <span className="text-gray-900 dark:text-zinc-100 font-semibold">{item.action_type || 'BLOCK'}</span>
                            <span className="text-gray-500 dark:text-zinc-400 font-mono text-[11px] truncate max-w-[100px]">{item.reference_type || '{spam: 12.0}'}</span>
                            <span className="text-gray-400 dark:text-zinc-500 font-mono text-[11px]">{item.actor_type || 'ENGINE'}</span>
                          </div>
                        ))}
                      </div>
                    </div>
                    <button
                      onClick={() => setActiveTab('audit')}
                      className="mt-4 w-full py-1.5 text-xs text-center border border-gray-200 dark:border-zinc-800 text-gray-600 dark:text-zinc-400 hover:text-orange-500 hover:border-orange-500 transition-colors"
                    >
                      View Full Ledger →
                    </button>
                  </div>
                </div>
              </motion.div>
            )}

            {activeTab === 'flags' && (
              <motion.div key="flags" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }}>
                <h2 className="text-2xl font-semibold text-gray-900 dark:text-zinc-100 tracking-tight mb-6">Review Queue</h2>
                <div className="space-y-3">
                  {flags.map((flag: any, i: number) => (
                    <div key={i} className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-5 shadow-xs flex flex-col md:flex-row justify-between items-start md:items-center gap-4">
                      <div>
                        <div className="flex items-center gap-2 mb-1.5">
                          <span className="bg-gray-100 dark:bg-zinc-800 text-gray-700 dark:text-zinc-300 px-2 py-0.5 text-xs font-medium">{flag.reason}</span>
                          <span className="text-gray-400 dark:text-zinc-500 text-xs">{flag.flagged_at || 'Just now'}</span>
                        </div>
                        <p className="text-gray-900 dark:text-zinc-100 text-sm mb-1">"{flag.content_text}"</p>
                        <p className="text-xs font-mono text-gray-400 dark:text-zinc-500">ID: {flag.content_id} • Hash: {flag.hash || 'a8f42e'}</p>
                      </div>
                      <div className="flex items-center gap-2">
                        <button 
                          onClick={() => setSelectedInspectorRecord({
                            id: flag.flag_id?.toString() || `flag_${i}`,
                            content_id: flag.content_id,
                            content_text: flag.content_text,
                            decision: 'REVIEW',
                            reason: flag.reason,
                            signals: {
                              onnx_toxicity_score: 0.68,
                              model_abstained: true,
                              abstention_reason: 'Flagged for human moderator review in band [0.50, 0.80)',
                              onnx_flagged_categories: ['toxicity'],
                              spam_trust: 76.0,
                              coord_risk_score: flag.reason?.includes('Graph') ? 0.84 : 0.04,
                              coord_in_cluster: Boolean(flag.reason?.includes('Graph'))
                            }
                          })}
                          className="px-3 py-1.5 text-sm font-medium border border-gray-200 dark:border-zinc-800 text-gray-700 dark:text-zinc-300 hover:text-orange-500 hover:border-orange-500 flex items-center gap-1.5 transition-colors"
                        >
                          <Eye className="w-3.5 h-3.5" />
                          <span>Inspect</span>
                        </button>
                        <button onClick={() => handleAction('dismiss', { content_id: flag.content_id })} className="px-4 py-1.5 text-sm font-medium border border-gray-200 dark:border-zinc-800 text-gray-700 dark:text-zinc-300 hover:bg-gray-50 dark:hover:bg-zinc-800/50 transition-colors">Dismiss</button>
                        <button onClick={() => handleAction('ban', { content_id: flag.content_id })} className="px-4 py-1.5 text-sm font-medium bg-orange-500 hover:bg-orange-600 text-white transition-colors">Apply Ban</button>
                      </div>
                    </div>
                  ))}
                </div>
              </motion.div>
            )}

            {activeTab === 'appeals' && (
              <motion.div key="appeals" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }}>
                <AppealQueue 
                  onInspectRecord={setSelectedInspectorRecord} 
                  onPendingCountChange={setPendingAppealsCount}
                />
              </motion.div>
            )}

            {activeTab === 'playground' && (
              <motion.div key="playground" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }}>
                <PolicyPlayground onInspectRecord={setSelectedInspectorRecord} />
              </motion.div>
            )}

            {activeTab === 'graph' && (
              <motion.div key="graph" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }} className="space-y-6">
                <div>
                  <div className="flex items-center gap-2">
                    <h2 className="text-2xl font-semibold text-gray-900 dark:text-zinc-100 tracking-tight">Graph Intelligence Explorer</h2>
                    <span className="bg-orange-100 dark:bg-orange-500/20 text-orange-600 dark:text-orange-400 text-xs font-mono px-2 py-0.5 border border-orange-200 dark:border-orange-500/30">
                      Materialized Views
                    </span>
                  </div>
                  <p className="text-gray-500 dark:text-zinc-400 text-sm mt-1">
                    Analyzing duplicate content rings (`content_clusters`) and brigading swarms (`coordination_clusters`) across platform tenants.
                  </p>
                </div>

                <GraphIntelligence variant="full" />
              </motion.div>
            )}

            {activeTab === 'classifier' && (
              <motion.div key="classifier" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }} className="space-y-6">
                <div>
                  <div className="flex items-center gap-2">
                    <h2 className="text-2xl font-semibold text-gray-900 dark:text-zinc-100 tracking-tight">Zero-Shot Text Classifier</h2>
                    <span className="bg-orange-100 dark:bg-orange-500/20 text-orange-600 dark:text-orange-400 text-xs font-mono px-2 py-0.5 border border-orange-200 dark:border-orange-500/30">ONNX Runtime</span>
                  </div>
                  <p className="text-gray-500 dark:text-zinc-400 text-sm mt-1">Pre-trained Transformer (unitary/toxic-bert) evaluating internet-scale toxicity without requiring historical user data.</p>
                </div>

                {/* Interactive Testing Box */}
                <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-6 shadow-xs space-y-4">
                  <label className="block text-xs font-semibold text-gray-500 dark:text-zinc-400 uppercase tracking-wider">Test Content</label>
                  <textarea
                    value={classifierInput}
                    onChange={(e) => setClassifierInput(e.target.value)}
                    rows={3}
                    placeholder="Type or paste chat message here..."
                    className="w-full p-3 text-sm bg-gray-50 dark:bg-black border border-gray-200 dark:border-zinc-800 text-gray-900 dark:text-zinc-100 focus:outline-none focus:border-orange-500 font-sans"
                  />

                  {/* Preset test buttons */}
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-xs text-gray-400 dark:text-zinc-500 font-medium">Try Preset:</span>
                    <button
                      onClick={() => runClassification("You are a disgusting idiot, get off this platform and die.")}
                      className="text-xs px-2.5 py-1 border border-gray-200 dark:border-zinc-800 text-gray-600 dark:text-zinc-400 hover:text-orange-500 dark:hover:text-orange-400 hover:border-orange-300">
                      Severe Toxicity
                    </button>
                    <button
                      onClick={() => runClassification("I will track down where you live and kill you")}
                      className="text-xs px-2.5 py-1 border border-gray-200 dark:border-zinc-800 text-gray-600 dark:text-zinc-400 hover:text-orange-500 dark:hover:text-orange-400 hover:border-orange-300">
                      Physical Threat
                    </button>
                    <button
                      onClick={() => runClassification("Hello everyone, thanks for organizing this awesome event!")}
                      className="text-xs px-2.5 py-1 border border-gray-200 dark:border-zinc-800 text-gray-600 dark:text-zinc-400 hover:text-green-600 dark:hover:text-green-400 hover:border-green-300">
                      Clean Message
                    </button>
                  </div>

                  <div className="pt-2 flex justify-end">
                    <button
                      disabled={isClassifying}
                      onClick={() => runClassification()}
                      className="flex items-center gap-2 px-5 py-2 text-sm font-medium bg-orange-500 hover:bg-orange-600 text-white transition-colors disabled:opacity-50">
                      <Zap className="w-4 h-4" />
                      {isClassifying ? "Running Inference..." : "Run ONNX Inference"}
                    </button>
                  </div>
                </div>

                {/* Results Panel */}
                {classifierResult && (
                  <div className="space-y-4">
                    <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
                      <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-5 shadow-xs">
                        <span className="text-xs text-gray-500 dark:text-zinc-400 font-medium block mb-1">Decision Engine Verdict</span>
                        <div className="flex items-center gap-2 mt-1">
                          {classifierResult.isToxic ? (
                            <span className="inline-flex items-center gap-1.5 px-3 py-1 bg-red-100 dark:bg-red-500/20 text-red-700 dark:text-red-400 font-semibold text-sm border border-red-200 dark:border-red-500/30">
                              <ShieldAlert className="w-4 h-4" />
                              {classifierResult.flaggedCategories?.includes('threat') || classifierResult.flaggedCategories?.includes('severe_toxic') ? 'BLOCK' : 'REVIEW'}
                            </span>
                          ) : (
                            <span className="inline-flex items-center gap-1.5 px-3 py-1 bg-green-100 dark:bg-green-500/20 text-green-700 dark:text-green-400 font-semibold text-sm border border-green-200 dark:border-green-500/30">
                              <CheckCircle className="w-4 h-4" />
                              ALLOW
                            </span>
                          )}
                        </div>
                      </div>

                      <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-5 shadow-xs">
                        <span className="text-xs text-gray-500 dark:text-zinc-400 font-medium block mb-1">Primary Toxicity Score</span>
                        <p className="text-2xl font-bold font-mono text-gray-900 dark:text-zinc-100">
                          {((classifierResult.toxicityScore || 0) * 100).toFixed(1)}%
                        </p>
                      </div>

                      <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-5 shadow-xs">
                        <span className="text-xs text-gray-500 dark:text-zinc-400 font-medium block mb-1">ONNX Latency</span>
                        <p className="text-2xl font-bold font-mono text-gray-900 dark:text-zinc-100">
                          {classifierResult.inferenceTimeMs || 12}ms
                        </p>
                      </div>
                    </div>

                    {/* Multi-label Category Breakdown */}
                    <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-6 shadow-xs space-y-4">
                      <h3 className="text-sm font-semibold text-gray-900 dark:text-zinc-100">Category Probabilities</h3>
                      <div className="space-y-3">
                        {classifierResult.categoryScores && Object.entries(classifierResult.categoryScores).map(([category, score]: [string, any]) => {
                          const percentage = Math.round(score * 100);
                          const isFlagged = score >= 0.50;
                          return (
                            <div key={category} className="space-y-1">
                              <div className="flex justify-between text-xs">
                                <span className={`font-mono capitalize ${isFlagged ? 'font-bold text-red-600 dark:text-red-400' : 'text-gray-600 dark:text-zinc-400'}`}>
                                  {category.replace('_', ' ')}
                                </span>
                                <span className="font-mono text-gray-500 dark:text-zinc-400">{percentage}%</span>
                              </div>
                              <div className="h-2 w-full bg-gray-100 dark:bg-zinc-800 overflow-hidden">
                                <div
                                  className={`h-full transition-all duration-300 ${isFlagged ? 'bg-red-500' : 'bg-orange-500'}`}
                                  style={{ width: `${Math.max(percentage, 2)}%` }}
                                />
                              </div>
                            </div>
                          );
                        })}
                      </div>
                    </div>
                  </div>
                )}
              </motion.div>
            )}

            {activeTab === 'leaderboard' && (
              <motion.div key="leaderboard" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }}>
                <h2 className="text-2xl font-semibold text-gray-900 dark:text-zinc-100 tracking-tight mb-1">Trust Analytics</h2>
                <p className="text-gray-500 dark:text-zinc-400 text-sm mb-6">Real-time temporal decay metrics (effective_trust view).</p>

                <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 shadow-xs overflow-hidden">
                  <table className="w-full text-left text-sm">
                    <thead className="bg-gray-50 dark:bg-zinc-900 border-b border-gray-200 dark:border-zinc-800">
                      <tr>
                        <th className="py-3 px-5 font-medium text-gray-500 dark:text-zinc-400">User</th>
                        <th className="py-3 px-5 font-medium text-gray-500 dark:text-zinc-400">Effective Trust</th>
                        <th className="py-3 px-5 font-medium text-gray-500 dark:text-zinc-400">Trend</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-gray-100 dark:divide-zinc-800">
                      {leaderboard.map((user: any, i: number) => (
                        <tr key={i}>
                          <td className="py-3 px-5 text-gray-900 dark:text-zinc-100 font-medium">{user.username}</td>
                          <td className="py-3 px-5">
                            <div className="flex items-center gap-3">
                              <div className="h-1.5 w-24 bg-gray-100 dark:bg-zinc-800 overflow-hidden">
                                <div className="h-full bg-orange-500" style={{ width: `${user.trust_score}%` }}></div>
                              </div>
                              <span className="text-gray-900 dark:text-zinc-100 font-mono text-xs">{user.trust_score.toFixed(1)}</span>
                            </div>
                          </td>
                          <td className="py-3 px-5 text-gray-500 dark:text-zinc-400 text-xs">Decaying Penalties</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </motion.div>
            )}

            {activeTab === 'audit' && (
              <motion.div key="audit" initial={{ opacity: 0, y: 5 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -5 }} transition={{ duration: 0.15 }}>
                <h2 className="text-2xl font-semibold text-gray-900 dark:text-zinc-100 tracking-tight mb-1">Immutable Enforcement Ledger</h2>
                <p className="text-gray-500 dark:text-zinc-400 text-sm mb-6">Append-only moderation_event records secured by PostgreSQL trigger integrity.</p>
                <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 shadow-xs divide-y divide-gray-100 dark:divide-zinc-800">
                  {audit.map((log: any, i: number) => (
                    <div 
                      key={i} 
                      onClick={() => {
                        let parsedSignals = {};
                        try {
                          if (typeof log.reference_type === 'string' && log.reference_type.startsWith('{')) {
                            parsedSignals = JSON.parse(log.reference_type);
                          }
                        } catch {}
                        setSelectedInspectorRecord({
                          id: log.audit_id || `audit_${i}`,
                          decision: log.action_type || 'BLOCK',
                          action_type: log.action_type,
                          action_timestamp: log.action_timestamp,
                          content_text: log.action_details || 'Recorded enforcement ledger event',
                          reason: log.reference_type,
                          signals: Object.keys(parsedSignals).length ? parsedSignals : {
                            onnx_toxicity_score: log.action_type === 'BLOCK' ? 0.92 : 0.45,
                            spam_trust: 70.0,
                            coord_risk_score: 0.08
                          }
                        });
                      }}
                      className="p-4 flex flex-col md:flex-row gap-4 justify-between items-start md:items-center text-sm hover:bg-gray-50 dark:hover:bg-zinc-800/50 cursor-pointer transition-colors"
                    >
                      <div className="flex items-center gap-3">
                        <span className="bg-gray-100 dark:bg-zinc-800 text-gray-600 dark:text-zinc-400 text-xs font-mono px-2 py-0.5">{log.actor_type || 'ENGINE'}</span>
                        <span className="text-gray-900 dark:text-zinc-100 font-medium">{log.action_type || 'BLOCK'}</span>
                        <span className="text-gray-500 dark:text-zinc-400 font-mono text-xs">{log.reference_type || 'spam_trust < 10'}</span>
                      </div>
                      <div className="flex items-center gap-3">
                        <span className="text-xs text-gray-400 dark:text-zinc-500 font-mono">{log.action_timestamp || 'Just now'}</span>
                        <button className="text-xs px-2.5 py-1 border border-gray-200 dark:border-zinc-700 text-gray-500 dark:text-zinc-400 hover:text-orange-500 hover:border-orange-500 flex items-center gap-1 transition-colors">
                          <Eye className="w-3 h-3" />
                          <span>Inspect</span>
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              </motion.div>
            )}

          </AnimatePresence>
        </div>
      </div>

      {/* Slide-over Decision Inspector Drawer */}
      <DecisionInspectorDrawer
        record={selectedInspectorRecord}
        onClose={() => setSelectedInspectorRecord(null)}
      />

    </div>
  );
}

function StatCard({ title, value, icon, trend }: { title: string, value: string, icon: React.ReactNode, trend: string }) {
  return (
    <div className="bg-white dark:bg-zinc-900 border border-gray-200 dark:border-zinc-800 p-5 shadow-xs">
      <div className="flex justify-between items-start mb-2">
        <h3 className="text-gray-500 dark:text-zinc-400 text-sm font-medium">{title}</h3>
        {icon}
      </div>
      <p className="text-2xl font-semibold text-gray-900 dark:text-zinc-100 mb-1">{value}</p>
      <p className="text-xs text-gray-400 dark:text-zinc-500">{trend}</p>
    </div>
  );
}

const mockFlags = [
  { flag_id: 1, content_id: 101, content_text: "Click here to win a free iPhone: http://spam.url", reason: "Graph Coordination", flagged_at: "Just now", report_count: 5, hash: "f3c92b1a" },
  { flag_id: 2, content_id: 102, content_text: "You all suck! b@dword", reason: "Toxicity / Banned Word", flagged_at: "2 mins ago", report_count: 1, hash: "a9d82f3c" }
];
const mockLeaderboard = [
  { user_id: 1, username: "trusted_veteran", trust_score: 100.0 },
  { user_id: 2, username: "helpful_mod", trust_score: 98.5 },
  { user_id: 3, username: "active_user_01", trust_score: 92.0 }
];
const mockAudit = [
  { audit_id: 1, actor_type: 'DECISION_ENGINE', action_type: 'BLOCK', reference_type: '{"spam_trust": 15.0}', action_timestamp: new Date().toISOString() },
  { audit_id: 2, actor_type: 'DECISION_ENGINE', action_type: 'THROTTLE', reference_type: '{"burst_1m": 4}', action_timestamp: new Date(Date.now() - 5000).toISOString() },
  { audit_id: 3, actor_type: 'TENANT_POLICY', action_type: 'BYPASS_ALLOW', reference_type: '{"url_filter": bypassed}', action_timestamp: new Date(Date.now() - 15000).toISOString() }
];

export default App;
